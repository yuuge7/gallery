package dev.yuuge7.gallery.data.library

import android.content.Context
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.data.MediaDetailsReader
import dev.yuuge7.gallery.data.ML_MIN_PX
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.Attempts
import dev.yuuge7.gallery.data.Originals
import dev.yuuge7.gallery.data.await
import dev.yuuge7.gallery.ui.MediaAccess
import dev.yuuge7.gallery.ui.mediaAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reads, on the device, what duplicates, places and text search need from every photo and video:
 * a fingerprint and sharpness from a small thumbnail, the GPS position (turned into a town name
 * from the bundled list) and, while "Search by what's in photos" is on, the words in each photo.
 * Incremental: only new or changed files.
 */
class MediaInfoWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (mediaAccess(applicationContext) != MediaAccess.Full) return Result.success()
        val container = (applicationContext as GalleryApp).container
        val dao = container.searchDb.libraryDao()
        val readText = suspend { container.settings.fromDisk.first().labelIndexing }
        val recognizer = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
        try {
            val places = container.placeNames()
            // Positions read while the place list couldn't be (or an older list): name them now.
            if (places != null) {
                val unnamed = dao.allInfo().filter { it.latitude != null && it.longitude != null && it.place == null }
                val named = unnamed.mapNotNull { row -> places.nearest(row.latitude!!, row.longitude!!)?.let { row.copy(place = it) } }
                if (named.isNotEmpty()) writeLock.withLock { dao.putInfo(withoutTextUnlessOn(named, readText())) }
            }
            // Photos scanned before Gallery was allowed to read locations have none: look again, once.
            if (!Originals.locationReadable(applicationContext)) {
                container.settings.setPositionsRead(false)
            } else if (!container.settings.positionsRead()) {
                if (!readMissingPositions(container.media.current() ?: return Result.retry(), dao, places)) return Result.retry()
                container.settings.setPositionsRead(true)
            }
            repeat(MAX_PASSES) {
                val items = container.media.current() ?: return Result.retry()
                val known = dao.infoVersions().associateBy { it.mediaId }
                val gone = container.media.goneIds(known.keys, items)
                if (gone.isNotEmpty()) writeLock.withLock { dao.forget(gone) }

                val text = readText()
                val todo = items.filter { item ->
                    val k = known[item.id]
                    k == null || k.dateModified != item.dateModified || (text && !item.isVideo && !k.textScanned) || !k.colorRead
                }
                if (todo.isEmpty()) return Result.success()
                if (!scan(todo, dao, recognizer, readText, places)) return Result.retry()
            }
        } catch (e: SQLiteException) {
            // Storage full or the database busy: a failure would stop the scan until the next launch.
            Log.w(TAG, "Media info write failed", e)
            return Result.retry()
        } finally {
            if (recognizer.isInitialized()) recognizer.value.close()
        }
        return Result.success()
    }

    /** False when stopped part way. */
    private suspend fun readMissingPositions(items: List<MediaItem>, dao: LibraryDao, places: PlaceNames?): Boolean {
        val without = dao.allInfo().filter { it.latitude == null }.associate { it.mediaId to it.dateModified }
        for (item in items) {
            if (without[item.id] != item.dateModified) continue
            if (isStopped) return false
            val (lat, lon) = position(item) ?: continue
            writeLock.withLock { dao.setPosition(item.id, item.dateModified, lat, lon, places?.nearest(lat, lon)) }
        }
        return true
    }

    /** [rows] as they may be written: without their words when reading text is [on] no longer. */
    private fun withoutTextUnlessOn(rows: List<MediaInfoEntity>, on: Boolean): List<MediaInfoEntity> =
        if (on) rows else rows.map { if (it.text == null && !it.textScanned) it else it.copy(text = null, textScanned = false) }

    /** False when stopped part way. */
    private suspend fun scan(
        todo: List<MediaItem>,
        dao: LibraryDao,
        recognizer: Lazy<TextRecognizer>,
        readText: suspend () -> Boolean,
        places: PlaceNames?,
    ): Boolean {
        val batch = ArrayList<MediaInfoEntity>(BATCH)
        // Rows that only lacked their color: updated in place, not rewritten from [existing].
        val colors = ArrayList<Triple<Long, Long, Int>>(BATCH)
        val existing = dao.allInfo().associateBy { it.mediaId }
        suspend fun flush() {
            if (batch.isEmpty() && colors.isEmpty()) return
            writeLock.withLock {
                // Words read before "Search by what's in photos" went off (and were deleted) must not
                // be written back after the wipe: the setting is checked under the wipe's lock.
                if (batch.isNotEmpty()) dao.putInfo(withoutTextUnlessOn(batch.toList(), readText()))
                colors.forEach { (id, version, color) -> dao.setColor(id, version, color) }
            }
            batch.clear()
            colors.clear()
        }
        val location = Originals.locationReadable(applicationContext)
        todo.forEachIndexed { i, item ->
            if (isStopped) {
                flush()
                return false
            }
            val old = existing[item.id]?.takeIf { it.dateModified == item.dateModified }
            val needsColor = old != null && old.color == null && old.dhash != 0L
            val row = try {
                when {
                    // Same file version, only its text is missing: keep what was read already.
                    old != null && readText() && !item.isVideo && !old.textScanned ->
                        old.copy(text = readTextOf(item, recognizer), textScanned = true, color = if (needsColor) readColor(item) else old.color)
                    // Only its color is missing (read before database version 5).
                    old != null -> {
                        if (needsColor) colors += Triple(item.id, item.dateModified, readColor(item))
                        null
                    }
                    else -> read(item, location, places, if (readText()) recognizer else null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A passing failure is tried again on the next pass; [read] has counted its own.
                // After a few, the row is written empty so it isn't read on every pass.
                if (e !is RetryLater) Log.w(TAG, "Reading ${item.id} failed", e)
                if (e is RetryLater || !failures.failed(item.id, item.dateModified)) null
                else MediaInfoEntity(item.id, item.dateModified, 0L, -1f, null, null, null, null, null, textScanned = !item.isVideo)
            }
            if (row != null) batch += row
            if (batch.size + colors.size >= BATCH) flush()
            if (i % 20 == 0) setProgress(workDataOf(KEY_DONE to i, KEY_TOTAL to todo.size))
        }
        flush()
        return true
    }

    private suspend fun read(item: MediaItem, location: Boolean, places: PlaceNames?, recognizer: Lazy<TextRecognizer>?): MediaInfoEntity {
        val resolver = applicationContext.contentResolver
        var dhash = 0L
        var sharpness = -1f
        var tiny: ByteArray? = null
        var color: Int? = null
        runCatching {
            val thumb = resolver.loadThumbnail(item.uri, Size(HASH_PX, HASH_PX), null)
            try {
                val px = pixels(thumb)
                val (w, h) = thumb.width to thumb.height
                color = ImageHash.meanColor(px)
                val gray = toGray(px)
                dhash = ImageHash.dHash(gray, w, h).let { if (it == 0L) 1L else it }
                sharpness = ImageHash.sharpness(gray, w, h)
                tiny = ImageHash.tiny(gray, w, h)
            } finally {
                thumb.recycle()
            }
        }.onFailure {
            if (it is CancellationException) throw it
            // Without its thumbnail the photo has no hash and would never be checked for copies.
            Log.w(TAG, "Thumbnail of ${item.id} unreadable", it)
            if (!failures.failed(item.id, item.dateModified)) throw RetryLater()
        }
        val (lat, lon) = if (location) position(item) ?: (null to null) else (null to null)
        val place = if (lat != null && lon != null) places?.nearest(lat, lon) else null
        val text = if (recognizer != null && !item.isVideo) readTextOf(item, recognizer) else null
        return MediaInfoEntity(
            mediaId = item.id,
            dateModified = item.dateModified,
            dhash = dhash,
            sharpness = sharpness,
            tiny = tiny,
            latitude = lat,
            longitude = lon,
            place = place,
            text = text,
            textScanned = recognizer != null && !item.isVideo,
            color = color,
        )
    }

    /**
     * Average color of a row read before colors were kept (database version 5). 0 (black, no hue)
     * when the thumbnail can't be read, so the row isn't tried again on every pass.
     */
    private fun readColor(item: MediaItem): Int = runCatching {
        val thumb = applicationContext.contentResolver.loadThumbnail(item.uri, Size(HASH_PX, HASH_PX), null)
        try {
            ImageHash.meanColor(pixels(thumb))
        } finally {
            thumb.recycle()
        }
    }.getOrDefault(0)

    private suspend fun readTextOf(item: MediaItem, recognizer: Lazy<TextRecognizer>): String? {
        if (item.isVideo) return null
        val bitmap = runCatching {
            applicationContext.contentResolver.loadThumbnail(item.uri, Size(TEXT_PX, TEXT_PX), null)
        }.getOrElse { return giveUpOnText(item, it) }
        // ML Kit refuses images under 32 px a side; too small to hold readable text anyway.
        if (bitmap.width < ML_MIN_PX || bitmap.height < ML_MIN_PX) {
            bitmap.recycle()
            return null
        }
        return try {
            val result = recognizer.value.process(InputImage.fromBitmap(bitmap, 0)).await()
            TextCleaner.clean(result.textBlocks.joinToString("\n") { it.text })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            giveUpOnText(item, e)
        } finally {
            bitmap.recycle()
        }
    }

    /** A passing failure is tried again on a later pass; after a few, the photo counts as having no text. */
    private fun giveUpOnText(item: MediaItem, cause: Throwable): String? {
        Log.w(TAG, "Reading the text of ${item.id} failed", cause)
        if (!failures.failed(item.id, item.dateModified)) throw RetryLater()
        return null
    }

    /** GPS position; only readable from the original file, with ACCESS_MEDIA_LOCATION. */
    private fun position(item: MediaItem): Pair<Double, Double>? = runCatching {
        val original = MediaStore.setRequireOriginal(item.uri)
        if (item.isVideo) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(applicationContext, original)
                MediaDetailsReader.parseIso6709(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            } finally {
                r.release()
            }
        } else {
            applicationContext.contentResolver.openInputStream(original)?.use { stream ->
                ExifInterface(stream).latLong?.let { it[0] to it[1] }
            }
        }
    }.getOrNull()?.takeIf { (a, b) -> !(a == 0.0 && b == 0.0) }

    /** The bitmap's ARGB pixels, row by row. */
    private fun pixels(bitmap: Bitmap): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        val src = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        src.getPixels(px, 0, w, 0, 0, w, h)
        if (src !== bitmap) src.recycle()
        return px
    }

    /** Luminance of each ARGB pixel, 0..255. */
    private fun toGray(px: IntArray): IntArray = IntArray(px.size) { i ->
        val c = px[i]
        (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
    }

    companion object {
        private const val TAG = "MediaInfoWorker"
        private val failures = Attempts()
        const val WORK_NAME = "media-info"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val HASH_PX = 128
        private const val TEXT_PX = 1280
        private const val BATCH = 25
        private const val MAX_PASSES = 3

        /** Held for every write, so "delete text" can't be undone by a worker finishing a photo. */
        val writeLock = Mutex()

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<MediaInfoWorker>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}

object TextCleaner {
    private const val MAX_CHARS = 4_000

    /** One line of words, without stray single symbols OCR finds in textures; null when nothing is left. */
    fun clean(raw: String): String? {
        val words = raw.split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { w -> w.count { it.isLetterOrDigit() } >= 2 }
        if (words.isEmpty()) return null
        return words.joinToString(" ").take(MAX_CHARS)
    }
}

/** Reading a photo failed in a way worth another try on a later pass: nothing is written for it. */
private class RetryLater : Exception()
