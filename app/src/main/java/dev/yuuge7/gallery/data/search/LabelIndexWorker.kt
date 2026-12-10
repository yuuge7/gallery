package dev.yuuge7.gallery.data.search

import android.content.Context
import android.util.Log
import android.util.Size
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.await
import dev.yuuge7.gallery.ui.MediaAccess
import dev.yuuge7.gallery.ui.mediaAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * Labels every image on-device with ML Kit's bundled model (no download, no network)
 * so search can find "dog", "beach", "food". Incremental: only new or edited images.
 */
class LabelIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // With limited access the library is only what the user picked: indexing it would make
        // every other photo look deleted and throw its labels away.
        if (mediaAccess(applicationContext) != MediaAccess.Full) return Result.success()
        val container = (applicationContext as GalleryApp).container
        val dao = container.searchDb.labelDao()
        val labeler = lazy {
            ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(CONFIDENCE).build())
        }
        try {
            // Photos taken while a pass runs are picked up by the next pass, not left for the next launch.
            repeat(MAX_PASSES) {
                val images = container.media.media.filterNotNull().first().filter { !it.isVideo }
                val indexed = dao.indexed().associate { it.mediaId to it.dateModified }
                val gone = container.media.goneIds(indexed.keys, images)
                if (gone.isNotEmpty()) dao.forget(gone)

                val todo = images.filter { indexed[it.id] != it.dateModified }
                if (todo.isEmpty()) return Result.success()
                if (!label(todo, dao, labeler.value)) return Result.retry()
            }
        } finally {
            if (labeler.isInitialized()) labeler.value.close()
        }
        return Result.success()
    }

    /** False when the worker was stopped part way. */
    private suspend fun label(todo: List<MediaItem>, dao: LabelDao, labeler: ImageLabeler): Boolean {
        val resolver = applicationContext.contentResolver
        todo.forEachIndexed { i, item ->
            if (isStopped) return false
            val labels = try {
                val bitmap = resolver.loadThumbnail(item.uri, Size(INPUT_PX, INPUT_PX), null)
                try {
                    labeler.process(InputImage.fromBitmap(bitmap, 0)).await()
                } finally {
                    bitmap.recycle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Unreadable or broken file: record it with no labels, so every later pass doesn't
                // try it again. An edit (new dateModified) gets it another look.
                Log.w(TAG, "Labeling failed for ${item.id}", e)
                emptyList()
            }
            dao.replace(item.id, item.dateModified, labels.map { LabelEntity(item.id, it.text, it.confidence) })
            if (i % 10 == 0) setProgress(workDataOf(KEY_DONE to i, KEY_TOTAL to todo.size))
        }
        return true
    }

    companion object {
        private const val TAG = "LabelIndexWorker"
        const val WORK_NAME = "label-index"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val CONFIDENCE = 0.7f
        private const val INPUT_PX = 384
        private const val MAX_PASSES = 3

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<LabelIndexWorker>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
