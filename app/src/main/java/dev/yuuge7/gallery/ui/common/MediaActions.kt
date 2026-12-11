package dev.yuuge7.gallery.ui.common

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.yuuge7.gallery.data.ArchiveWorker
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * A system confirmation request split into chunks (MediaStore takes at most
 * [MediaActions.MAX_PER_REQUEST] items per request), launched one after another.
 */
internal class ChunkedRequest(
    val chunks: List<List<MediaItem>>,
    val build: (List<MediaItem>) -> IntentSender,
    val onApproved: suspend (applied: List<MediaItem>) -> Unit,
) {
    var next = 0
    val applied = ArrayList<MediaItem>()
}

internal class Pending {
    var request: ChunkedRequest? = null
    var archive: List<MediaItem>? = null
    var archiveDone: (() -> Unit)? = null
}

/**
 * Every change to the library goes through MediaStore requests. Android shows its own
 * confirmation dialog unless the user granted "Media management" (MANAGE_MEDIA).
 */
class MediaActions internal constructor(
    private val context: Context,
    private val repo: MediaRepository,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val launcher: ManagedActivityResultLauncher<IntentSenderRequest, ActivityResult>,
    private val pending: Pending,
    private val zipLauncher: ManagedActivityResultLauncher<String, Uri?>,
    private val notifyLauncher: ManagedActivityResultLauncher<String, Boolean>,
    /** Moves an open viewer to this item (a restored photo, a moved copy). */
    private val focus: (Long) -> Unit,
) {
    private fun plural(n: Int, one: String, many: String) = if (n == 1) one else "$n $many"

    /**
     * Asks Android to confirm a change to [items]. Big selections go as several requests of at most
     * [MAX_PER_REQUEST] items (MediaStore refuses more), each confirmed in turn. [onApproved] gets
     * the items whose requests were approved, also when the user stops part way.
     */
    private fun request(
        items: List<MediaItem>,
        build: (List<MediaItem>) -> IntentSender,
        onApproved: suspend (applied: List<MediaItem>) -> Unit,
    ) {
        if (items.isEmpty()) return
        val req = ChunkedRequest(items.chunked(MAX_PER_REQUEST), build, onApproved)
        pending.request = req
        launchNext(req)
    }

    /** Launches the next chunk of [req], or finishes it when none is left. */
    internal fun launchNext(req: ChunkedRequest) {
        if (pending.request !== req) return
        if (req.next >= req.chunks.size) {
            finish(req)
            return
        }
        val sender = try {
            req.build(req.chunks[req.next])
        } catch (e: Exception) {
            Log.w(TAG, "Creating a MediaStore request failed", e)
            message(if (req.chunks.size == 1 && req.chunks[0].size == 1) "Can't change this item" else "Can't change these items")
            finish(req)
            return
        }
        launcher.launch(IntentSenderRequest.Builder(sender).build())
    }

    /** Result of the system dialog for the current chunk of the pending request. */
    internal fun onRequestResult(approved: Boolean) {
        val req = pending.request ?: return
        if (approved) {
            req.applied += req.chunks[req.next]
            req.next++
            launchNext(req)
        } else {
            finish(req)
        }
    }

    private fun finish(req: ChunkedRequest) {
        if (pending.request === req) pending.request = null
        val applied = req.applied.toList()
        if (applied.isNotEmpty()) scope.launch { req.onApproved(applied) }
    }

    fun share(items: List<MediaItem>) {
        if (items.isEmpty()) return
        if (!items.all(::canShare)) {
            message(if (items.size == 1) "This file can't be shared from here" else "Some of these files can't be shared from here")
            return
        }
        // Every URI travels in the intent; thousands overflow Android's 1 MB binder limit and crash.
        if (items.size > MAX_SHARE) {
            message("Can't share more than $MAX_SHARE items at once. Use Zip for big selections.")
            return
        }
        val uris = items.map { it.uri }
        val mime = items.map { it.mimeType }.distinct().singleOrNull()
            ?: if (items.all { it.isVideo }) "video/*" else if (items.none { it.isVideo }) "image/*" else "*/*"
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        intent.type = mime
        intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        launchOrComplain(Intent.createChooser(intent, null), "Couldn't share")
    }

    /** "Use as": wallpaper, contact photo and so on, offered by other apps. */
    fun useAs(item: MediaItem) {
        val intent = Intent(Intent.ACTION_ATTACH_DATA)
            .setDataAndType(item.uri, item.mimeType)
            .putExtra("mimeType", item.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        launchOrComplain(Intent.createChooser(intent, "Use as"), "No app can use this photo")
    }

    private fun launchOrComplain(intent: Intent, error: String) {
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            // No matching app, or the intent was still too big for the binder.
            Log.w(TAG, "startActivity failed", e)
            message(error)
        }
    }

    /** "Moved to trash" / "5 items moved to trash" / "3 of 5 items moved to trash" (stopped part way). */
    private fun count(applied: Int, total: Int, one: String, many: String) =
        if (applied < total) "$applied of $total $many" else plural(applied, one.replaceFirstChar { it.uppercase() }, many)

    fun trash(items: List<MediaItem>, onDone: () -> Unit = {}) {
        request(items, { repo.trashRequest(it, true) }) { trashed ->
            onDone()
            val result = snackbar.showSnackbar(
                count(trashed.size, items.size, "moved to trash", "items moved to trash"),
                actionLabel = "Undo",
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                request(trashed, { repo.trashRequest(it, false) }) { restored -> focus(restored.first().id) }
            }
        }
    }

    fun restore(items: List<MediaItem>, onDone: () -> Unit = {}) {
        request(items, { repo.trashRequest(it, false) }) { restored ->
            onDone()
            snackbar.showSnackbar(count(restored.size, items.size, "restored", "items restored"))
        }
    }

    fun deleteForever(items: List<MediaItem>, onDone: () -> Unit = {}) {
        request(items, { repo.deleteRequest(it) }) { deleted ->
            onDone()
            snackbar.showSnackbar(count(deleted.size, items.size, "deleted", "items deleted"))
        }
    }

    fun setFavorite(items: List<MediaItem>, favorite: Boolean, onDone: () -> Unit = {}) {
        request(items, { repo.favoriteRequest(it, favorite) }) { changed ->
            onDone()
            if (changed.size < items.size) {
                snackbar.showSnackbar("${changed.size} of ${items.size} items ${if (favorite) "added to" else "removed from"} Favorites")
            } else if (items.size > 1) {
                snackbar.showSnackbar(if (favorite) "Added to Favorites" else "Removed from Favorites")
            }
        }
    }

    fun moveTo(items: List<MediaItem>, relativePath: String, onDone: () -> Unit = {}) {
        request(items, { repo.writeRequest(it) }) { granted ->
            val moved = repo.moveTo(granted, relativePath)
            onDone()
            // A move into Download/ makes a new item: let an open viewer follow it.
            moved.newIds.values.firstOrNull()?.let(focus)
            snackbar.showSnackbar(result(moved.count, items.size, "moved", "move", relativePath))
        }
    }

    fun copyTo(items: List<MediaItem>, relativePath: String) {
        if (items.isEmpty()) return
        scope.launch {
            val n = repo.copyTo(items, relativePath)
            snackbar.showSnackbar(result(n, items.size, "copied", "copy", relativePath))
        }
    }

    /** "Moved to Trips", "3 items copied to Trips", "Couldn't move 2 of 5 items". */
    private fun result(done: Int, total: Int, past: String, verb: String, relativePath: String): String {
        val folder = folderName(relativePath)
        return when {
            done == total -> if (total == 1) "${past.replaceFirstChar { it.uppercase() }} to $folder" else "$total items $past to $folder"
            total == 1 -> "Couldn't $verb to $folder"
            else -> "Couldn't $verb ${total - done} of $total items"
        }
    }

    fun rename(item: MediaItem, newBaseName: String) {
        val name = cleanFileName(newBaseName)
        if (name.isEmpty()) {
            message("Enter a name with letters or numbers")
            return
        }
        if (name == item.baseName) return
        request(listOf(item), { repo.writeRequest(it) }) {
            val saved = repo.rename(item, name)
            when {
                saved == null -> snackbar.showSnackbar("Couldn't rename")
                // MediaStore picks "name (1)" when the name is taken in that folder.
                saved.substringBeforeLast('.') != name -> snackbar.showSnackbar("\"$name\" is taken here. Renamed to $saved")
            }
        }
    }

    /**
     * Opens a map app at the given place. Returns false when none could open it; the caller says so,
     * because it is shown in a sheet whose window would cover the snackbar.
     */
    fun openMap(latitude: Double, longitude: Double): Boolean {
        val at = "%.6f,%.6f".format(Locale.ROOT, latitude, longitude)
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, "geo:$at?q=$at".toUri()))
            true
        } catch (e: Exception) {
            Log.w(TAG, "No map app for geo:", e)
            false
        }
    }

    /**
     * Zip the selection into a file the user picks (the save dialog opens in Download).
     * The selection stays until a place is chosen, so backing out of the dialog loses nothing.
     */
    fun archive(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        pending.archive = items
        pending.archiveDone = onDone
        // Progress shows in a notification too, so the user can leave the app during big zips.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !ArchiveWorker.canNotify(context)) {
            notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            pickArchiveTarget()
        }
    }

    internal fun pickArchiveTarget() {
        val items = pending.archive ?: return
        try {
            zipLauncher.launch(ArchiveWorker.suggestedName(items))
        } catch (e: ActivityNotFoundException) {
            pending.archive = null
            message("No app can save files on this device")
        }
    }

    internal fun startArchive(target: Uri?) {
        val items = pending.archive
        val onDone = pending.archiveDone
        pending.archive = null
        pending.archiveDone = null
        if (target == null) return
        if (items == null) {
            // The app was closed while the save dialog was open: what was selected is gone, but
            // the dialog already created an empty file. Remove it rather than leave a 0-byte zip.
            scope.launch(Dispatchers.IO) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
            }
            message("Zip cancelled: select the photos again")
            return
        }
        val name = displayName(target) ?: ArchiveWorker.suggestedName(items)
        val id = ArchiveWorker.enqueue(context, target, name, items)
        onDone?.invoke()
        scope.launch {
            val info = WorkManager.getInstance(context).getWorkInfoByIdFlow(id)
                .filterNotNull()
                .first { it.state.isFinished }
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val done = info.outputData.getInt(ArchiveWorker.KEY_WRITTEN, 0)
                    val total = info.outputData.getInt(ArchiveWorker.KEY_COUNT, 0)
                    snackbar.showSnackbar(
                        if (done == total) "Saved ${plural(total, "1 item", "items")} to $name"
                        else "Saved $done of $total items to $name. Some couldn't be read.",
                        duration = SnackbarDuration.Long,
                    )
                }
                WorkInfo.State.FAILED -> snackbar.showSnackbar(
                    info.outputData.getString(ArchiveWorker.KEY_ERROR) ?: "Couldn't create the zip file"
                )
                else -> snackbar.showSnackbar("Zip cancelled")
            }
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    fun message(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    companion object {
        private const val TAG = "MediaActions"
        const val MAX_SHARE = 500

        /** MediaProvider refuses trash/delete/favorite/write requests for more items than this. */
        const val MAX_PER_REQUEST = 2000

        /**
         * A file or folder name MediaStore accepts and shows: no path or reserved characters, and no
         * leading dot (a hidden file or folder that would vanish from every gallery).
         */
        fun cleanFileName(raw: String): String =
            raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "").trim().trimStart('.').trim()

        /**
         * Only content:// links can be passed to other apps; a file:// one (a file another app opened
         * with Gallery) makes Android throw FileUriExposedException.
         */
        fun canShare(item: MediaItem): Boolean = item.uri.scheme == ContentResolver.SCHEME_CONTENT

        fun folderName(relativePath: String) = relativePath.trimEnd('/').substringAfterLast('/')

        fun canManageMedia(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)
    }
}

val LocalMediaActions = staticCompositionLocalOf<MediaActions> { error("No MediaActions") }

@Composable
fun rememberMediaActions(repo: MediaRepository, snackbar: SnackbarHostState, focus: (Long) -> Unit): MediaActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = remember { Pending() }
    val holder = remember { arrayOfNulls<MediaActions>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        holder[0]?.onRequestResult(result.resultCode == Activity.RESULT_OK)
    }
    val zipLauncher = rememberLauncherForActivityResult(CreateZipDocument()) { holder[0]?.startArchive(it) }
    // Granted or not, go on to the save dialog: the zip works without notifications.
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        holder[0]?.pickArchiveTarget()
    }
    return remember(launcher, zipLauncher, notifyLauncher) {
        MediaActions(context, repo, scope, snackbar, launcher, pending, zipLauncher, notifyLauncher, focus).also { holder[0] = it }
    }
}

/** "Save as" for a zip file, opening in the Download folder. */
private class CreateZipDocument : ActivityResultContracts.CreateDocument("application/zip") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(DocumentsContract.EXTRA_INITIAL_URI, ArchiveWorker.DOWNLOADS)
}
