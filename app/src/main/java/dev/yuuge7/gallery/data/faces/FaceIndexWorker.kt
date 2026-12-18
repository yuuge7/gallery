package dev.yuuge7.gallery.data.faces

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import android.graphics.Bitmap
import android.graphics.Rect
import android.database.sqlite.SQLiteException
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.data.Attempts
import dev.yuuge7.gallery.data.ML_MIN_PX
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.await
import dev.yuuge7.gallery.data.decodeBitmap
import dev.yuuge7.gallery.ui.MediaAccess
import dev.yuuge7.gallery.ui.mediaAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Finds faces in every photo (ML Kit, on-device), embeds them (AdaFace, on-device) and
 * groups similar faces into people. Incremental: only new or edited photos are processed.
 * Several photos are decoded and searched at once; embedding runs one face at a time.
 */
class FaceIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // With limited access the library is only what the user picked: indexing it would make every
        // other photo look deleted and throw its faces, people and names away.
        if (mediaAccess(applicationContext) != MediaAccess.Full) return Result.success()
        val container = (applicationContext as GalleryApp).container
        val dao = container.searchDb.faceDao()
        val enabled = suspend { container.settings.fromDisk.first().faceGrouping }
        if (!enabled()) return Result.success()
        var detector: FaceDetector? = null
        var embedder: FaceEmbedder? = null
        try {
            // Detection got better: look at every photo again (kept faces keep their person).
            if ((dao.meta(KEY_DETECTION) ?: 0L) < DETECTION_VERSION) {
                dao.invalidateIndexed()
                dao.setMeta(FaceMetaEntity(KEY_DETECTION, DETECTION_VERSION))
            }
            // New face model: only photos that had faces need another look (detection is the same).
            if ((dao.meta(KEY_EMBEDDING) ?: 0L) < EMBEDDING_VERSION) {
                dao.invalidateWithFaces()
                dao.setMeta(FaceMetaEntity(KEY_EMBEDDING, EMBEDDING_VERSION))
            }
            // Photos taken while a pass runs are picked up by the next pass, not left for the next launch.
            repeat(MAX_PASSES) {
                val images = (container.media.current() ?: return Result.retry()).filter { !it.isVideo }
                val indexed = dao.indexed().associate { it.mediaId to it.dateModified }
                val gone = container.media.goneIds(indexed.keys, images)
                if (gone.isNotEmpty() && enabled()) {
                    lock.withLock {
                        dao.forget(gone)
                        dao.deleteEmptyPeople()
                        dao.fixCovers()
                    }
                }

                val todo = images.filter { indexed[it.id] != it.dateModified }
                if (todo.isEmpty()) {
                    // Every photo in the library is scanned: rows still marked for a re-scan belong
                    // to photos in the trash, which must not hold the regroup back for 30 days.
                    cluster(dao, allScanned = true)
                    return Result.success()
                }
                val d = detector ?: newDetector().also { detector = it }
                val e = embedder ?: FaceEmbedder(applicationContext).also { embedder = it }
                val embedLock = Mutex()
                val done = AtomicInteger()
                val gate = Semaphore(PARALLEL)
                coroutineScope {
                    for (item in todo) {
                        gate.acquire()
                        if (isStopped || !enabled()) {
                            gate.release()
                            break
                        }
                        launch(Dispatchers.Default) {
                            try {
                                val faces = try {
                                    detect(item, d, e, embedLock)
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (t: Throwable) {
                                    Log.w(TAG, "Face scan failed for ${item.id}", t)
                                    null
                                }
                                // A failed scan (unreadable file, out of memory) keeps the faces found
                                // before, with their people. A passing failure is tried again on the next
                                // pass; after a few it is only marked done so it isn't retried on every
                                // pass. An edit (new dateModified) gets it another look.
                                val giveUp = faces == null && failures.failed(item.id, item.dateModified)
                                // Checked under the lock "Turn off and delete" takes, so nothing lands after the wipe.
                                writeLock.withLock {
                                    if (enabled()) {
                                        if (faces != null) dao.replace(item.id, item.dateModified, faces)
                                        else if (giveUp) dao.markIndexed(item.id, item.dateModified)
                                    }
                                }
                                val n = done.incrementAndGet()
                                // Group as we go so People fills in while indexing runs.
                                if (n % 50 == 0) cluster(dao, unclear = false)
                                if (n % 5 == 0) setProgress(workDataOf(KEY_DONE to n, KEY_TOTAL to todo.size))
                            } finally {
                                gate.release()
                            }
                        }
                    }
                }
                if (!enabled()) return Result.success()
                if (isStopped) return Result.retry()
                cluster(dao)
            }
        } catch (e: SQLiteException) {
            // Storage full or the database busy: a failure would stop indexing until the next launch.
            Log.w(TAG, "Face index write failed", e)
            return Result.retry()
        } finally {
            detector?.close()
            embedder?.close()
        }
        return Result.success()
    }

    private fun newDetector(): FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            // Small enough for faces in group photos; MIN_FACE_PX still drops ones too small to recognize.
            .setMinFaceSize(0.04f)
            .build()
    )

    private suspend fun detect(item: MediaItem, detector: FaceDetector, embedder: FaceEmbedder, embedLock: Mutex): List<FaceEntity> {
        val bitmap = decodeBitmap(applicationContext, item.uri, DECODE_PX)
        try {
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            // ML Kit refuses images under 32 px a side, and no face that small could be recognized.
            if (bitmap.width < ML_MIN_PX || bitmap.height < ML_MIN_PX) return emptyList()
            val faces = detector.process(InputImage.fromBitmap(bitmap, 0)).await()
                .filter { it.boundingBox.width() >= MIN_FACE_PX && abs(it.headEulerAngleY) <= MAX_YAW }
                .sortedByDescending { it.boundingBox.width() }
                .let(::dropNested)
                .take(MAX_FACES)
            if (faces.isEmpty()) return emptyList()
            val crops = ArrayList<Bitmap>(faces.size)
            val embeddings: List<FloatArray>
            val sharpness: List<Float>
            try {
                faces.mapTo(crops) { FaceEmbedder.alignedCrop(bitmap, it) }
                embeddings = embedLock.withLock { crops.map(embedder::embed) }
                sharpness = crops.map(FaceEmbedder::sharpness)
            } finally {
                crops.forEach { it.recycle() }
            }
            return faces.mapIndexed { i, face ->
                val box = face.boundingBox
                FaceEntity(
                    mediaId = item.id,
                    left = (box.left / w).coerceIn(0f, 1f),
                    top = (box.top / h).coerceIn(0f, 1f),
                    right = (box.right / w).coerceIn(0f, 1f),
                    bottom = (box.bottom / h).coerceIn(0f, 1f),
                    embedding = Embeddings.toBytes(embeddings[i]),
                    sharpness = sharpness[i],
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * ML Kit sometimes reports one big face twice, as a box inside another box. Both crops align
     * to the same landmarks, so they would be "two people" with identical faces. Keeps the larger.
     */
    private fun dropNested(faces: List<Face>): List<Face> {
        val kept = ArrayList<Face>()
        for (f in faces) {
            val b = f.boundingBox
            val inside = kept.any { k ->
                val o = Rect(k.boundingBox)
                o.intersect(b) && o.width().toLong() * o.height() >= 0.5 * b.width().toLong() * b.height()
            }
            if (!inside) kept += f
        }
        return kept
    }

    companion object {
        private const val TAG = "FaceIndexWorker"
        const val WORK_NAME = "face-index"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val DECODE_PX = 1280
        private const val MIN_FACE_PX = 48
        private const val MAX_YAW = 35f
        private const val MAX_FACES = 12
        private const val MAX_PASSES = 3

        /** Photos decoded and searched at once; ML Kit and decoding use their own threads. */
        private const val PARALLEL = 3

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<FaceIndexWorker>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        /** Serializes grouping with the user's edits (merge, rename, reset). */
        val lock = Mutex()

        /**
         * Held for each photo's face write. Deleting everything takes it too, after the setting is
         * off, so a scan still finishing can't write its faces back afterwards.
         */
        val writeLock = Mutex()

        private val failures = Attempts()

        /** Assigns ungrouped faces to people, then merges people that turned out to be the same. */
        suspend fun cluster(dao: FaceDao, unclear: Boolean = true, allScanned: Boolean = false) =
            lock.withLock { clusterLocked(dao, unclear, allScanned) }

        /** Bump when detection changes enough that every photo should be scanned again. */
        const val DETECTION_VERSION = 2L
        private const val KEY_DETECTION = "detection_version"

        /** Bump when the embedding model changes: photos with faces are embedded again. */
        const val EMBEDDING_VERSION = 2L
        private const val KEY_EMBEDDING = "embedding_version"

        /** Bump when grouping changes enough that existing groups should be redone. */
        const val GROUPING_VERSION = 6L
        private const val KEY_GROUPING = "grouping_version"

        /**
         * [unclear] = false skips blurry faces still waiting for a person: they rarely fit anyone
         * and re-scoring them against everyone every 50 photos adds up; the end of a pass does it.
         */
        internal suspend fun clusterLocked(dao: FaceDao, unclear: Boolean = true, allScanned: Boolean = false) {
            // Regroup once a pending re-scan is through, so it sees how sharp every face is.
            // [allScanned]: every photo outside the trash is done, whatever is still marked.
            if ((dao.meta(KEY_GROUPING) ?: 0L) < GROUPING_VERSION && (allScanned || dao.pendingRescans() == 0)) {
                regroupLocked(dao)
                dao.setMeta(FaceMetaEntity(KEY_GROUPING, GROUPING_VERSION))
                return
            }
            val faces = currentFaces(dao)
            val rejected = rejections(dao)
            val byId = HashMap<Long, Group>()
            val groups = dao.people().mapTo(ArrayList()) { p ->
                Group(p.id, p.name != null, FaceEmbedder.DIM).also { byId[p.id] = it }
            }
            val unassigned = ArrayList<FaceVec>()
            for (f in faces) {
                val v = FaceVec(f.id, f.mediaId, Embeddings.fromBytes(f.embedding), FaceQuality.isClear(f.sharpness), framed = f.framed)
                val g = f.personId?.let(byId::get)
                if (g != null) g.add(v) else if (unclear || v.clear) unassigned += v
            }
            var temp = -1L
            val changed = HashSet<Group>(FaceGrouping.assign(groups, unassigned, rejected) { temp-- })
            val merges = FaceGrouping.planMerges(groups, rejected, focus = changed)
            val gone = merges.mapTo(HashSet()) { it.first }
            merges.forEach { (_, into) -> changed += into }
            // "Not this person" answers about a person merged away now apply to who they joined.
            val moved = merges.filter { (from, into) -> from.id > 0 && into.id > 0 }.map { (from, into) -> from.id to into.id }
            write(dao, groups.filter { it !in gone && it in changed }, gone.filter { it.id > 0 }.map { it.id }, false, moved)
        }

        /**
         * Groups every face again from scratch, then lets each new group continue the old person
         * it overlaps most, so names and hidden flags stay with the right faces.
         */
        private suspend fun regroupLocked(dao: FaceDao) {
            val faces = currentFaces(dao)
            val rejected = rejections(dao)
            val old = dao.people().associateBy { it.id }
            val oldPersonOf = faces.mapNotNull { f -> f.personId?.let { f.id to it } }.toMap()
            val named = old.values.filter { it.name != null }.mapTo(HashSet()) { it.id }
            val vecs = faces.map {
                val owner = it.personId?.takeIf { p -> p in named } ?: 0L
                FaceVec(it.id, it.mediaId, Embeddings.fromBytes(it.embedding), FaceQuality.isClear(it.sharpness), owner, it.framed)
            }
            val groups = FaceGrouping.groupAll(vecs).toMutableList()
            val preferred = old.values.filter { it.name != null || it.hidden }.mapTo(HashSet()) { it.id }
            val heirs = FaceGrouping.inherit(groups, oldPersonOf, rejected, preferred)
            val fresh = groups.mapIndexed { i, g ->
                val personId = heirs[i]
                Group(personId ?: -(i + 1L), personId?.let { old[it]?.name } != null, FaceEmbedder.DIM).also { n ->
                    g.members.forEach(n::add)
                }
            }.toMutableList()
            // A face the user took away from a person stays away, even if it regroups with them.
            val strays = ArrayList<FaceVec>()
            for (g in fresh) {
                val out = g.members.filter { g.id in rejected[it.id].orEmpty() }
                if (out.isNotEmpty()) {
                    val keep = g.members.filter { it !in out }
                    g.clear()
                    keep.forEach(g::add)
                    strays += out
                }
            }
            fresh.removeAll { it.count == 0 }
            var temp = -(groups.size + 1L)
            FaceGrouping.assign(fresh, strays, rejected) { temp-- }
            val kept = fresh.mapNotNullTo(HashSet()) { g -> g.id.takeIf { it > 0 } }
            write(dao, fresh, old.keys.filter { it !in kept }, true)
        }

        /** Faces embedded by the current model; ones still waiting to be embedded again are left out. */
        private suspend fun currentFaces(dao: FaceDao): List<FaceRow> =
            dao.allFaces().filter { it.embedding.size == FaceEmbedder.BYTES }

        private suspend fun rejections(dao: FaceDao): Map<Long, Set<Long>> =
            dao.rejections().groupBy({ it.faceId }, { it.personId }).mapValues { it.value.toSet() }

        /** Saves [groups] (new ones get a row) and removes [deleted] people, in one transaction. */
        private suspend fun write(
            dao: FaceDao,
            groups: List<Group>,
            deleted: List<Long>,
            unassignFirst: Boolean,
            moved: List<Pair<Long, Long>> = emptyList(),
        ) {
            val live = groups.filter { it.count > 0 }
            val writes = live.map { g -> GroupWrite(g.id, g.members.map { it.id }, Embeddings.toBytes(g.centroid), g.cover()?.id) }
            dao.applyGrouping(writes, deleted, unassignFirst, moved).forEachIndexed { i, id -> live[i].id = id }
        }
    }
}
