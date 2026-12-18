package dev.yuuge7.gallery.data

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContentUris
import android.content.pm.ServiceInfo
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/**
 * Copies or moves a selection into a folder. Runs as a foreground worker, like [ArchiveWorker]:
 * thousands of videos take minutes and must not stop half way when the user leaves the app.
 *
 * Each finished item is written down, so a run the system stopped and starts again carries on
 * where it was instead of copying everything twice. A copy's new row is written down too before its
 * bytes are, so an item whose copy finished just before the process died is not copied again.
 */
class FileOpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val target = inputData.getString(KEY_TARGET) ?: return Result.failure()
        val move = inputData.getBoolean(KEY_MOVE, false)
        val idsFile = inputData.getString(KEY_IDS)?.let(::File) ?: return Result.failure()
        val doneFile = doneFile(idsFile)
        var keepFiles = false
        val folder = target.trimEnd('/').substringAfterLast('/')
        var ok = 0
        var total = 0
        try {
            if (!idsFile.isFile) return Result.failure(workDataOf(KEY_ERROR to "Interrupted. Please try again."))
            val ids = withContext(Dispatchers.IO) { idsFile.readLines() }.mapNotNull { it.trim().toLongOrNull() }
            val log = withContext(Dispatchers.IO) { if (doneFile.isFile) doneFile.readText() else "" }
            val earlier = DoneLog.decode(log)
            val finished = earlier.mapTo(HashSet()) { it.id }
            ok = earlier.count { it.ok }
            var newId = earlier.firstNotNullOfOrNull { it.newId }
            val container = (applicationContext as GalleryApp).container
            // MediaStore not readable right now: try again later, with the lists of what is done kept.
            val library = container.media.current() ?: return Result.retry().also { keepFiles = true }
            val byId = library.associateBy { it.id }
            total = ids.size
            var done = finished.size
            var lastReport = 0L

            // Written down without a cancellable suspension first: a copy that finished must be counted
            // even when the work is being cancelled right now.
            suspend fun record(id: Long, success: Boolean, created: Long?) {
                // Moved as a copy (into Download/): the photo has a new id. Its albums and "not
                // duplicates" answers follow it, before the old id is forgotten as deleted. Done
                // before the line is written: killed in between, the rerun must still carry them
                // over (the original is already deleted), and doing it twice changes nothing.
                if (success && created != null) {
                    withContext(NonCancellable) {
                        runCatching { container.library.replaced(id, created) }
                            .onFailure { Log.w(TAG, "Couldn't carry albums over to $created", it) }
                    }
                }
                doneFile.appendText(DoneLog.line(id, success, created))
                finished += id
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

            // Copies started in an earlier run that never got to the done list: a finished one counts,
            // a partial one was removed and the item is copied again below.
            for ((id, copy) in DoneLog.interrupted(log)) {
                val uri = copy.toUri()
                when (container.media.settleInterruptedCopy(uri, id, byId[id], move)) {
                    MediaRepository.Settled.Moved ->
                        withContext(Dispatchers.IO) { record(id, true, runCatching { ContentUris.parseId(uri) }.getOrNull()) }
                    MediaRepository.Settled.Copied -> withContext(Dispatchers.IO) { record(id, true, null) }
                    MediaRepository.Settled.NotCopied -> Unit
                    // Copying it again could leave two copies: wait until MediaStore answers.
                    MediaRepository.Settled.Unknown -> return Result.retry().also { keepFiles = true }
                }
            }

            // Selected items no longer in the library (trashed or deleted since): failed, but counted,
            // so the progress reaches its total.
            ids.filter { it !in finished && it !in byId }.forEach { id ->
                withContext(Dispatchers.IO) { record(id, false, null) }
            }
            val todo = ids.filter { it !in finished }.mapNotNull(byId::get)
            if (todo.isNotEmpty()) {
                startForeground(move, folder, done, total)
                val started = { item: MediaItem, copy: Uri -> doneFile.appendText(DoneLog.start(item.id, copy.toString())) }
                if (move) {
                    container.media.moveTo(todo, target, started) { item, moved, created -> record(item.id, moved, created) }
                } else {
                    container.media.copyTo(todo, target, started) { item, copied -> record(item.id, copied, null) }
                }
            }
            notifyDone(move, folder, ok, total)
            return Result.success(workDataOf(KEY_OK to ok, KEY_COUNT to total, KEY_NEW_ID to (newId ?: -1L)))
        } catch (e: CancellationException) {
            // Stopped by the system: WorkManager runs it again and the done list says where to go on.
            if (isStopped && !cancelledByUser()) {
                keepFiles = true
            } else {
                stopped.update { it + (id to ok) }
                notifyStopped(move, folder, ok, total)
            }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "File operation failed", e)
            // Say how far it got, so a retry of the whole selection isn't a surprise double copy.
            val message = failedMessage(move, ok, total)
            notifyFailed(folder, message)
            return Result.failure(workDataOf(KEY_ERROR to message, KEY_OK to ok, KEY_COUNT to total))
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
        } catch (e: CancellationException) {
            // Cancelled meanwhile (the user's Cancel, or the system): stop, don't carry on.
            throw e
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

    private fun notifyStopped(move: Boolean, folder: String, ok: Int, total: Int) {
        if (appVisible() || !ArchiveWorker.canNotify(applicationContext)) return
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_folder)
            .setContentTitle(stoppedMessage(move, ok, total))
            .setContentText(folder)
            .setAutoCancel(true)
            .build()
        @Suppress("MissingPermission") // checked by canNotify
        NotificationManagerCompat.from(applicationContext).notify(doneId, notification)
    }

    private fun notifyFailed(folder: String, message: String) {
        if (appVisible() || !ArchiveWorker.canNotify(applicationContext)) return
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_folder)
            .setContentTitle(message)
            .setContentText(folder)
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

    /**
     * The finished items of a run, one "id ok newId" line each, and a "start id uri" line for each
     * copy made, written before its bytes are.
     */
    object DoneLog {
        fun line(id: Long, ok: Boolean, newId: Long?) = "$id ${if (ok) 1 else 0} ${newId ?: -1}\n"

        fun start(id: Long, copy: String) = "$START$id $copy\n"

        /** Copies started but never finished or failed: item id to the new row's uri. */
        fun interrupted(text: String): Map<Long, String> {
            val started = LinkedHashMap<Long, String>()
            text.lineSequence().filter { it.startsWith(START) }.forEach { line ->
                val parts = line.removePrefix(START).trim().split(' ')
                val id = parts.getOrNull(0)?.toLongOrNull() ?: return@forEach
                parts.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { started[id] = it }
            }
            decode(text).forEach { started.remove(it.id) }
            return started
        }

        private const val START = "start "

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

        /** How many items each run the user cancelled had copied or moved, until the app asks. */
        private val stopped = MutableStateFlow<Map<UUID, Int>>(emptyMap())

        /**
         * How many items the cancelled run [id] got done: the worker says so once it has really
         * stopped (an item being copied when Cancel was pressed still finishes). Null when unknown.
         */
        suspend fun awaitStopped(id: UUID): Int? {
            val count = withTimeoutOrNull(3_000) { stopped.map { it[id] }.filterNotNull().first() }
            stopped.update { it - id }
            return count
        }

        /** "Couldn't copy the items" / "Something went wrong after 40 of 100 items were copied" */
        fun failedMessage(move: Boolean, ok: Int, total: Int): String {
            val verb = if (move) "move" else "copy"
            val past = if (move) "moved" else "copied"
            return when {
                ok <= 0 -> "Couldn't $verb the items"
                ok >= total -> "${past.replaceFirstChar { it.uppercase() }} $ok of $total items"
                else -> "Something went wrong after $ok of $total items were $past. The rest weren't $past."
            }
        }

        /** "Copy stopped. 100 of 300 items copied" */
        fun stoppedMessage(move: Boolean, ok: Int?, total: Int): String {
            val head = if (move) "Move stopped" else "Copy stopped"
            val past = if (move) "moved" else "copied"
            return when {
                ok == null -> head
                ok == 0 -> "$head. Nothing was $past"
                total == 1 -> "$head. 1 item $past"
                else -> "$head. $ok of $total items $past"
            }
        }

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
