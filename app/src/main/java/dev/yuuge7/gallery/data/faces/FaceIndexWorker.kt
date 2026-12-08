package dev.yuuge7.gallery.data.faces

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.await
import dev.yuuge7.gallery.data.decodeBitmap
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Finds faces in every photo (ML Kit, on-device), embeds them (MobileFaceNet, on-device) and
 * groups similar faces into people. Incremental: only new or edited photos are processed.
 */
class FaceIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as GalleryApp).container
        val dao = container.searchDb.faceDao()
        var detector: FaceDetector? = null
        var embedder: FaceEmbedder? = null
        try {
            // Photos taken while a pass runs are picked up by the next pass, not left for the next launch.
            repeat(MAX_PASSES) {
                val images = container.media.media.filterNotNull().first().filter { !it.isVideo }
                val indexed = dao.indexed().associate { it.mediaId to it.dateModified }
                val live = images.mapTo(HashSet()) { it.id }
                val gone = indexed.keys.filter { it !in live }
                if (gone.isNotEmpty()) {
                    lock.withLock {
                        dao.forget(gone)
                        dao.deleteEmptyPeople()
                        dao.fixCovers()
                    }
                }

                val todo = images.filter { indexed[it.id] != it.dateModified }
                if (todo.isEmpty()) {
                    cluster(dao)
                    return Result.success()
                }
                val d = detector ?: newDetector().also { detector = it }
                val e = embedder ?: FaceEmbedder(applicationContext).also { embedder = it }
                todo.forEachIndexed { i, item ->
                    if (isStopped) return Result.retry()
                    val faces = runCatching { detect(item, d, e) }.getOrDefault(emptyList())
                    dao.replace(item.id, item.dateModified, faces)
                    // Group as we go so People fills in while indexing runs.
                    if (i % 25 == 24) cluster(dao)
                    if (i % 5 == 0) setProgress(workDataOf(KEY_DONE to i, KEY_TOTAL to todo.size))
                }
                cluster(dao)
            }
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
            .setMinFaceSize(0.08f)
            .build()
    )

    private suspend fun detect(item: MediaItem, detector: FaceDetector, embedder: FaceEmbedder): List<FaceEntity> {
        val bitmap = decodeBitmap(applicationContext, item.uri, DECODE_PX)
        try {
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            val faces = detector.process(InputImage.fromBitmap(bitmap, 0)).await()
                .filter { it.boundingBox.width() >= MIN_FACE_PX && abs(it.headEulerAngleY) <= MAX_YAW }
                .sortedByDescending { it.boundingBox.width() }
                .take(MAX_FACES)
            if (faces.isEmpty()) return emptyList()
            val crops = faces.map { FaceEmbedder.alignedCrop(bitmap, it) }
            val embeddings = crops.chunked(2).flatMap { embedder.embed(it[0], it.getOrNull(1)) }
            crops.forEach { it.recycle() }
            return faces.mapIndexed { i, face ->
                val box = face.boundingBox
                FaceEntity(
                    mediaId = item.id,
                    left = (box.left / w).coerceIn(0f, 1f),
                    top = (box.top / h).coerceIn(0f, 1f),
                    right = (box.right / w).coerceIn(0f, 1f),
                    bottom = (box.bottom / h).coerceIn(0f, 1f),
                    embedding = Embeddings.toBytes(embeddings[i]),
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        const val WORK_NAME = "face-index"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val DECODE_PX = 1280
        private const val MIN_FACE_PX = 48
        private const val MAX_YAW = 35f
        private const val MAX_FACES = 12
        private const val MAX_PASSES = 3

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

        /** Assigns ungrouped faces to people, then merges people that turned out to be the same. */
        suspend fun cluster(dao: FaceDao) = lock.withLock { clusterLocked(dao) }

        internal suspend fun clusterLocked(dao: FaceDao) {
            val clusters = dao.people()
                .map { Cluster(it.id, it.name != null, Embeddings.fromBytes(it.centroid), it.faceCount) }
                .toMutableList()
            val changed = LinkedHashSet<Cluster>()
            for (face in dao.unassignedFaces()) {
                val e = Embeddings.fromBytes(face.embedding)
                val hit = FaceClustering.nearest(clusters, e)
                if (hit != null && hit.second >= FaceClustering.ASSIGN) {
                    hit.first.add(e)
                    changed += hit.first
                    dao.assign(face.id, hit.first.id)
                } else {
                    val id = dao.insertPerson(
                        PersonEntity(centroid = Embeddings.toBytes(e), faceCount = 1, coverFaceId = face.id)
                    )
                    clusters += Cluster(id, false, e, 1)
                    dao.assign(face.id, id)
                }
            }
            for ((from, into) in FaceClustering.planMerges(clusters)) {
                dao.merge(from.id, into.id)
                changed -= from
                changed += into
            }
            changed.forEach { dao.updateCentroid(it.id, Embeddings.toBytes(it.centroid), it.count) }
            dao.deleteEmptyPeople()
            dao.fixCovers()
        }
    }
}
