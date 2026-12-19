package dev.yuuge7.gallery.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packs the chosen photos and videos into one zip file at a place the user picked (SAF), so a
 * month of pictures can be carried to a USB stick in one go. Originals are only read, never changed.
 *
 * Runs as a foreground worker: big video selections take minutes and must survive leaving the app.
 */
class ArchiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val target = inputData.getString(KEY_TARGET)?.toUri() ?: return Result.failure()
        val idsFile = inputData.getString(KEY_IDS)?.let(::File) ?: return Result.failure()
        val name = inputData.getString(KEY_NAME).orEmpty()
        var keepIds = false
        try {
            if (!idsFile.isFile) return fail(target, "The zip was interrupted. Please try again.")
            val ids = withContext(Dispatchers.IO) { idsFile.readLines() }.mapNotNull { it.trim().toLongOrNull() }
            val container = (applicationContext as GalleryApp).container
            val library = container.media.current() ?: return Result.retry().also { keepIds = true }
            val byId = library.associateBy { it.id }
            val items = ids.mapNotNull(byId::get).sortedBy { it.dateTaken }
            if (items.isEmpty()) return fail(target, "Nothing to archive")
            startForeground(name, 0)
            val written = write(target, items, name)
            // Every item unreadable: an empty zip is no success.
            if (written == 0) {
                return fail(target, if (items.size == 1) "Couldn't read this item" else "Couldn't read any of these items")
            }
            // Counted against what was chosen: items gone from the library meanwhile are missing too.
            notifyDone(name, written, ids.size)
            return Result.success(workDataOf(KEY_WRITTEN to written, KEY_COUNT to ids.size))
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Cancelled by the user: remove the half-written zip. Stopped by the system (time
            // limit, low memory): WorkManager runs it again, which rewrites the same file, so
            // keep both the file and the list of items for that run.
            if (!isStopped || cancelledByUser()) deletePartial(target)
            else keepIds = true
            throw e
        } catch (e: SourceReadException) {
            // A photo that stopped being readable part way (removed card, deleted meanwhile): its entry
            // is half written, so the zip can't be finished. Not a free-space problem.
            Log.w(TAG, "Archive failed reading ${e.itemName}", e)
            return fail(target, "Couldn't read ${e.itemName}. The zip wasn't finished.")
        } catch (e: Exception) {
            Log.w(TAG, "Archive failed", e)
            return fail(target, if (e is java.io.IOException) "Couldn't write the zip file. Is there enough free space?" else "Couldn't create the zip file")
        } finally {
            if (!keepIds) idsFile.delete()
            notifications().cancel(progressId)
        }
    }

    /** Each archive has its own notifications, so several can run side by side. */
    private val progressId get() = NOTIFICATION_BASE + (id.hashCode() and 0xFFFF) * 2
    private val doneId get() = progressId + 1

    private fun notifications() = NotificationManagerCompat.from(applicationContext)

    /** Returns how many items made it into the zip (unreadable ones are skipped). */
    private suspend fun write(target: Uri, items: List<MediaItem>, name: String): Int = withContext(Dispatchers.IO) {
        val resolver = applicationContext.contentResolver
        val names = ArchiveNames.unique(items.map { it.displayName })
        val totalBytes = items.sumOf { it.size.coerceAtLeast(1) }.coerceAtLeast(1)
        var copiedBytes = 0L
        var lastReport = 0L
        var written = 0
        val buffer = ByteArray(1 shl 16)
        val out = resolver.openOutputStream(target, "wt") ?: throw java.io.IOException("No output stream")
        ZipOutputStream(out.buffered(1 shl 16)).use { zip ->
            // Photos and videos are already compressed; deflating again only costs time.
            zip.setLevel(Deflater.NO_COMPRESSION)
            items.forEachIndexed { i, item ->
                if (isStopped) throw kotlinx.coroutines.CancellationException("Stopped")
                val input = try {
                    // With location access the full file, place included, like a copy to a folder.
                    runCatching { resolver.openInputStream(Originals.uri(applicationContext, item)) }.getOrNull()
                        ?: resolver.openInputStream(item.uri)
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping ${item.id}", e)
                    null
                }
                val expectedEnd = copiedBytes + item.size.coerceAtLeast(1)
                if (input != null) {
                    input.use {
                        // Inside use: a failed header write (disk full) must still close the source.
                        zip.putNextEntry(ZipEntry(names[i]).apply { lastModifiedTime = FileTime.fromMillis(item.dateTaken) })
                        while (true) {
                            if (isStopped) throw kotlinx.coroutines.CancellationException("Stopped")
                            val n = try {
                                it.read(buffer)
                            } catch (e: java.io.IOException) {
                                throw SourceReadException(item.displayName, e)
                            }
                            if (n < 0) break
                            zip.write(buffer, 0, n)
                            copiedBytes += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 500) {
                                lastReport = now
                                report(name, copiedBytes, totalBytes, i, items.size)
                            }
                        }
                    }
                    zip.closeEntry()
                    written++
                }
                copiedBytes = maxOf(copiedBytes, expectedEnd)
            }
        }
        written
    }

    private suspend fun report(name: String, copied: Long, total: Long, index: Int, count: Int) {
        val percent = (copied * 100 / total).toInt().coerceIn(0, 100)
        setProgress(workDataOf(KEY_PERCENT to percent, KEY_DONE to index, KEY_TOTAL to count, KEY_NAME to name))
        startForeground(name, percent)
    }

    private suspend fun startForeground(name: String, percent: Int) {
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_archive)
            .setContentTitle("Creating $name")
            .setProgress(100, percent, false)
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

    /** Like [notifyFailed], only while the app isn't on screen to say it in a snackbar. */
    private fun notifyDone(name: String, written: Int, total: Int) {
        if ((applicationContext as GalleryApp).onScreen || !canNotify(applicationContext)) return
        val text = when {
            written < total -> "$written of $total items (some couldn't be read)"
            total == 1 -> "1 item"
            else -> "$total items"
        }
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_archive)
            .setContentTitle("Saved $name")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        @Suppress("MissingPermission") // checked by canNotify
        notifications().notify(doneId, notification)
    }

    /** The app shows a snackbar when it is on screen; otherwise the failure goes in a notification. */
    private fun notifyFailed(message: String) {
        if ((applicationContext as GalleryApp).onScreen || !canNotify(applicationContext)) return
        val notification = NotificationCompat.Builder(applicationContext, ensureChannel(applicationContext))
            .setSmallIcon(R.drawable.ic_stat_archive)
            .setContentTitle(message)
            .setContentText(inputData.getString(KEY_NAME))
            .setAutoCancel(true)
            .build()
        @Suppress("MissingPermission") // checked by canNotify
        notifications().notify(doneId, notification)
    }

    private suspend fun fail(target: Uri, message: String): Result {
        deletePartial(target)
        notifyFailed(message)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    /** Removes the half-written zip this worker created, never anything else. Runs even while cancelled. */
    private suspend fun deletePartial(target: Uri) = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { DocumentsContract.deleteDocument(applicationContext.contentResolver, target) }
    }

    /** The user's Cancel marks the work CANCELLED; a system stop leaves it to be run again. */
    private suspend fun cancelledByUser(): Boolean = withContext(NonCancellable) {
        WorkManager.getInstance(applicationContext).getWorkInfoByIdFlow(id).first()?.state == WorkInfo.State.CANCELLED
    }

    companion object {
        private const val TAG = "ArchiveWorker"
        /** Tag shared by every archive; each one also has its own unique work name. */
        const val TAG_ARCHIVE = "archive"
        const val KEY_TARGET = "target"
        const val KEY_IDS = "ids"
        const val KEY_NAME = "name"
        const val KEY_PERCENT = "percent"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"

        // Output keys differ from input and progress keys, so they can never shadow them.
        const val KEY_WRITTEN = "out_written"
        const val KEY_COUNT = "out_count"
        private const val CHANNEL = "archive"
        private const val NOTIFICATION_BASE = 7300

        /** Where the save dialog opens: the Download folder. */
        val DOWNLOADS: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")

        fun enqueue(context: Context, target: Uri, name: String, items: List<MediaItem>): UUID {
            // Work input is capped at 10 KB; a month of photos can be thousands of ids.
            val idsFile = File(context.cacheDir, "archive-${System.nanoTime()}.txt")
            idsFile.writeText(items.joinToString("\n") { it.id.toString() })
            val request = OneTimeWorkRequestBuilder<ArchiveWorker>()
                .addTag(TAG_ARCHIVE)
                .setInputData(
                    Data.Builder()
                        .putString(KEY_TARGET, target.toString())
                        .putString(KEY_IDS, idsFile.absolutePath)
                        .putString(KEY_NAME, name)
                        .build()
                )
                .build()
            // Independent work per archive: cancelling or failing one never touches another.
            WorkManager.getInstance(context).enqueueUniqueWork("$TAG_ARCHIVE-${request.id}", ExistingWorkPolicy.KEEP, request)
            return request.id
        }

        /** Notifications are a runtime permission only from Android 13; before that they're on unless blocked. */
        fun canNotify(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            }

        private fun ensureChannel(context: Context): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Zip archives", NotificationManager.IMPORTANCE_LOW))
            }
            return CHANNEL
        }

        /** "Photos 2026-11-03 to 2026-12-08.zip", or one date when everything is from the same day. */
        fun suggestedName(items: List<MediaItem>, zone: ZoneId = ZoneId.systemDefault()): String {
            if (items.isEmpty()) return "Photos.zip"
            val first = Instant.ofEpochMilli(items.minOf { it.dateTaken }).atZone(zone).toLocalDate()
            val last = Instant.ofEpochMilli(items.maxOf { it.dateTaken }).atZone(zone).toLocalDate()
            return if (first == last) "Photos $first.zip" else "Photos $first to $last.zip"
        }
    }
}

object ArchiveNames {
    /**
     * Zip entry names, one per input, unique ignoring case (USB sticks are usually FAT/exFAT):
     * a second "IMG_1.jpg" becomes "IMG_1 (2).jpg". Path separators, characters Windows refuses
     * (a drive "C:", control characters) and the names "." and ".." are replaced, so no extractor
     * can be led to write outside the folder it unpacks into.
     */
    fun unique(names: List<String>): List<String> {
        val used = HashSet<String>()
        return names.map { raw ->
            val clean = raw.replace(UNSAFE, "_").trim().takeUnless { it.isEmpty() || it.all { c -> c == '.' } } ?: "file"
            val dot = clean.lastIndexOf('.')
            val base = if (dot > 0) clean.substring(0, dot) else clean
            val ext = if (dot > 0) clean.substring(dot) else ""
            var candidate = clean
            var n = 2
            while (!used.add(candidate.lowercase())) {
                candidate = fit(base, " ($n)$ext")
                n++
            }
            candidate
        }
    }

    /** Longest file name most file systems take, in UTF-8 bytes. */
    private const val MAX_NAME_BYTES = 255

    /** [base] shortened (never inside a character) so that it and [tail] fit in [MAX_NAME_BYTES]. */
    private fun fit(base: String, tail: String): String {
        val room = MAX_NAME_BYTES - tail.toByteArray().size
        var end = base.length
        while (end > 0 && base.substring(0, end).toByteArray().size > room) end = base.offsetByCodePoints(end, -1)
        return base.substring(0, end) + tail
    }

    private val UNSAFE = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
}

/** Reading a source file failed (not writing the zip). */
private class SourceReadException(val itemName: String, cause: Throwable) : java.io.IOException(cause)
