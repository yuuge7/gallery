package dev.yuuge7.gallery.data

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Copies or moves a selection into a folder. Runs as a foreground worker, like [ArchiveWorker]:
 * thousands of videos take minutes and must not stop half way when the user leaves the app.
 *
 * Each finished item is written down, so a run the system stopped and starts again carries on
 * where it was instead of copying everything twice.
 */
class FileOpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val target = inputData.getString(KEY_TARGET) ?: return Result.failure()
        val move = inputData.getBoolean(KEY_MOVE, false)
        val idsFile = inputData.getString(KEY_IDS)?.let(::File) ?: return Result.failure()
        val doneFile = doneFile(idsFile)
        var keepFiles = false
        try {
            if (!idsFile.isFile) return Result.failure(workDataOf(KEY_ERROR to "Interrupted. Please try again."))
            val ids = withContext(Dispatchers.IO) { idsFile.readLines() }.mapNotNull { it.trim().toLongOrNull() }
            val earlier = withContext(Dispatchers.IO) { if (doneFile.isFile) DoneLog.decode(doneFile.readText()) else emptyList() }
            val finished = earlier.mapTo(HashSet()) { it.id }
            var ok = earlier.count { it.ok }
            var newId = earlier.firstNotNullOfOrNull { it.newId }
            val container = (applicationContext as GalleryApp).container
            val byId = container.media.media.filterNotNull().first().associateBy { it.id }
            val todo = ids.filter { it !in finished }.mapNotNull(byId::get)
            val total = ids.size
            var done = finished.size
            var lastReport = 0L
            val folder = target.trimEnd('/').substringAfterLast('/')

            suspend fun record(item: MediaItem, success: Boolean, created: Long?) {
                withContext(Dispatchers.IO) { doneFile.appendText(DoneLog.line(item.id, success, created)) }
                done++
                if (success) ok++
                if (newId == null) newId = created
                val now = System.currentTimeMillis()
                if (now - lastReport > 500 || done == total) {
                    lastReport = now
                    setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total, KEY_MOVE to move, KEY_FOLDER to folder))
                    startForeground(move, folder, done, total)
                }
            }

            if (todo.isNotEmpty()) {
                startForeground(move, folder, done, total)
                if (move) {
                    container.media.moveTo(todo, target) { item, moved, created -> record(item, moved, created) }
                } else {
                    container.media.copyTo(todo, target) { item, copied -> record(item, copied, null) }
                }
            }
            notifyDone(move, folder, ok, total)
            return Result.success(workDataOf(KEY_OK to ok, KEY_COUNT to total, KEY_NEW_ID to (newId ?: -1L)))
        } catch (e: CancellationException) {
            // Stopped by the system: WorkManager runs it again and the done list says where to go on.
            if (isStopped && !cancelledByUser()) keepFiles = true
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "File operation failed", e)
            return Result.failure(workDataOf(KEY_ERROR to if (move) "Couldn't move the items" else "Couldn't copy the items"))
        } finally {
            if (!keepFiles) {
                idsFile.delete()
                doneFile.delete()
            }
            NotificationManagerCompat.from(applicationContext).cancel(progressId)
        }
    }

    private val progressId get() = NOTIFICATION_BASE + (id.hashCode() and 0xFFFF) * 2
    private val doneId get() = progressId + 1

    private suspend fun startForeground(move: Boolean, folder: String, done: Int, total: Int) {
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_folder)
            .setContentTitle("${if (move) "Moving" else "Copying"} to $folder")
            .setContentText("$done of $total")
            .setProgress(total, done, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        try {
            setForeground(ForegroundInfo(progressId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
        } catch (e: Exception) {
            // Started while the app was in the background: keep going as a plain worker.
            Log.w(TAG, "No foreground service", e)
        }
    }

    /** The app shows a snackbar when it is on screen; otherwise the result goes in a notification. */
    private fun notifyDone(move: Boolean, folder: String, ok: Int, total: Int) {
        if (appVisible() || !ArchiveWorker.canNotify(applicationContext)) return
        val verb = if (move) "Moved" else "Copied"
        val text = if (ok == total) "$verb ${if (total == 1) "1 item" else "$total items"} to $folder"
        else "$verb $ok of $total items to $folder. Some couldn't be ${if (move) "moved" else "copied"}."
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_folder)
            .setContentTitle(text)
            .setAutoCancel(true)
            .build()
        @Suppress("MissingPermission") // checked by canNotify
        NotificationManagerCompat.from(applicationContext).notify(doneId, notification)
    }

    private fun appVisible(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    private suspend fun cancelledByUser(): Boolean = withContext(NonCancellable) {
        WorkManager.getInstance(applicationContext).getWorkInfoByIdFlow(id).first()?.state == WorkInfo.State.CANCELLED
    }

    /** One finished item of a run: whether it worked, and the new item a move created (Download/). */
    data class Done(val id: Long, val ok: Boolean, val newId: Long?)

    /** The finished items of a run, one "id ok newId" line each. */
    object DoneLog {
        fun line(id: Long, ok: Boolean, newId: Long?) = "$id ${if (ok) 1 else 0} ${newId ?: -1}\n"

        fun decode(text: String): List<Done> = text.lineSequence().mapNotNull { line ->
            val parts = line.trim().split(' ')
            val id = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            Done(id, parts.getOrNull(1) == "1", parts.getOrNull(2)?.toLongOrNull()?.takeIf { it > 0 })
        }.toList()
    }

    companion object {
        private const val TAG = "FileOpWorker"
        const val TAG_FILE_OP = "file-op"
        const val KEY_TARGET = "target"
        const val KEY_MOVE = "move"
        const val KEY_IDS = "ids"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_FOLDER = "folder"
        const val KEY_ERROR = "error"

        // Output keys differ from input and progress keys, so they can never shadow them.
        const val KEY_OK = "out_ok"
        const val KEY_COUNT = "out_count"
        const val KEY_NEW_ID = "out_new_id"
        private const val CHANNEL = "file_ops"
        private const val NOTIFICATION_BASE = 7400

        fun doneFile(idsFile: File) = File(idsFile.path + ".done")

        fun enqueue(context: Context, items: List<MediaItem>, relativePath: String, move: Boolean): UUID {
            // Work input is capped at 10 KB; a selection can be thousands of ids.
            val idsFile = File(context.cacheDir, "fileop-${System.nanoTime()}.txt")
            idsFile.writeText(items.joinToString("\n") { it.id.toString() })
            val request = OneTimeWorkRequestBuilder<FileOpWorker>()
                .addTag(TAG_FILE_OP)
                .setInputData(
                    Data.Builder()
                        .putString(KEY_TARGET, relativePath)
                        .putBoolean(KEY_MOVE, move)
                        .putString(KEY_IDS, idsFile.absolutePath)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("$TAG_FILE_OP-${request.id}", ExistingWorkPolicy.KEEP, request)
            return request.id
        }

        private fun ensureChannel(context: Context): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Copy and move", NotificationManager.IMPORTANCE_LOW))
            }
            return CHANNEL
        }
    }
}
