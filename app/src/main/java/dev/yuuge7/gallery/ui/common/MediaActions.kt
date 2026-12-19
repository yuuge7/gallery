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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.yuuge7.gallery.data.ArchiveWorker
import dev.yuuge7.gallery.data.FileOpWorker
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaRepository
import dev.yuuge7.gallery.data.Originals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

/**
 * What a confirmation request does once Android approves it. Kept as plain text with the request,
 * so a request answered after Android ended the process (while its dialog was open) still finishes.
 */
internal sealed interface RequestKind {
    data object Trash : RequestKind
    data object Restore : RequestKind
    /** "Undo" after a move to trash. */
    data object Untrash : RequestKind
    data object Delete : RequestKind
    data class Favorite(val on: Boolean) : RequestKind
    data class Move(val relativePath: String) : RequestKind
    data class Rename(val name: String) : RequestKind

    /** Needs the full items (names, folders), not only their ids. */
    val needsDetails: Boolean get() = this is Move || this is Rename

    fun encode(): String = when (this) {
        Trash -> "trash"
        Restore -> "restore"
        Untrash -> "untrash"
        Delete -> "delete"
        is Favorite -> "favorite:$on"
        is Move -> "move:$relativePath"
        is Rename -> "rename:$name"
    }

    companion object {
        /**
         * True when [kind] needs no confirmation for [items]: a move or rename of files Gallery
         * created itself, which it may change without a write grant. Trash, delete and favorites
         * always go through Android's own request.
         */
        fun skipsConfirmation(kind: RequestKind, items: List<MediaItem>): Boolean =
            kind.needsDetails && items.isNotEmpty() && items.all { it.ownedByApp }

        fun decode(value: String): RequestKind? = when {
            value == "trash" -> Trash
            value == "restore" -> Restore
            value == "untrash" -> Untrash
            value == "delete" -> Delete
            value.startsWith("favorite:") -> value.removePrefix("favorite:").toBooleanStrictOrNull()?.let(::Favorite)
            value.startsWith("move:") -> Move(value.removePrefix("move:"))
            value.startsWith("rename:") -> Rename(value.removePrefix("rename:"))
            else -> null
        }
    }
}

/**
 * A system confirmation request split into chunks (MediaStore takes at most
 * [MediaActions.MAX_PER_REQUEST] items per request), launched one after another.
 */
internal class ChunkedRequest(
    val kind: RequestKind,
    val chunks: List<List<MediaItem>>,
    /** How many items the user acted on (for "3 of 5 items" messages). */
    val total: Int,
    val onDone: () -> Unit,
    /** The items, written down so the request can finish after process death (see [Pending.Saver]). */
    val file: File,
) {
    var next = 0

    /** Items whose chunks were approved: always the first [next] chunks. */
    val applied: List<MediaItem> get() = chunks.take(next).flatten()
}

/** A [ChunkedRequest] as saved with the activity's state: everything but the items, which are in [file]. */
internal data class SavedRequest(val kind: RequestKind, val total: Int, val next: Int, val file: File)

internal class Pending {
    var request: ChunkedRequest? = null

    /** A request from before the process was ended, waiting for the result of its open dialog. */
    var restored: SavedRequest? = null
    var archive: List<MediaItem>? = null
    var archiveDone: (() -> Unit)? = null

    companion object {
        val Saver: Saver<Pending, Any> = listSaver(
            save = { p ->
                val r = p.request?.let { SavedRequest(it.kind, it.total, it.next, it.file) } ?: p.restored
                if (r == null) emptyList() else listOf(r.kind.encode(), r.total.toString(), r.next.toString(), r.file.path)
            },
            restore = { saved ->
                Pending().apply {
                    if (saved.size == 4) {
                        val kind = RequestKind.decode(saved[0])
                        val total = saved[1].toIntOrNull()
                        val next = saved[2].toIntOrNull()
                        if (kind != null && total != null && next != null) restored = SavedRequest(kind, total, next, File(saved[3]))
                    }
                }
            },
        )
    }
}

/** Items of a request, one "id video" line each, in order. */
internal object RequestFile {
    fun encode(items: List<MediaItem>): String = items.joinToString("\n") { "${it.id} ${if (it.isVideo) 1 else 0}" }

    fun decode(text: String): List<Pair<Long, Boolean>> = text.lineSequence().mapNotNull { line ->
        val parts = line.trim().split(' ')
        val id = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        id to (parts.getOrNull(1) == "1")
    }.toList()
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
     * [MAX_PER_REQUEST] items (MediaStore refuses more), each confirmed in turn. What [kind] does
     * then applies to the items whose requests were approved, also when the user stops part way.
     */
    private fun request(items: List<MediaItem>, kind: RequestKind, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        // Gallery may already change files it created (edited copies, copies to a folder): asking
        // Android to "allow Gallery to modify this photo" would only be an extra tap.
        if (RequestKind.skipsConfirmation(kind, items)) {
            scope.launch { approved(kind, items, items.size, onDone) }
            return
        }
        pending.request?.let { discard(it.file) }
        pending.restored?.let { discard(it.file) }
        pending.restored = null
        val file = File(context.cacheDir, "request-${System.nanoTime()}.txt")
        val text = RequestFile.encode(items)
        // Written before the dialog can return: a result after process death reads it back.
        runCatching { file.writeText(text) }.onFailure { Log.w(TAG, "Couldn't save the request", it) }
        val req = ChunkedRequest(kind, items.chunked(MAX_PER_REQUEST), items.size, onDone, file)
        pending.request = req
        launchNext(req)
    }

    private fun build(kind: RequestKind, items: List<MediaItem>): IntentSender = when (kind) {
        RequestKind.Trash -> repo.trashRequest(items, true)
        RequestKind.Restore, RequestKind.Untrash -> repo.trashRequest(items, false)
        RequestKind.Delete -> repo.deleteRequest(items)
        is RequestKind.Favorite -> repo.favoriteRequest(items, kind.on)
        is RequestKind.Move, is RequestKind.Rename -> repo.writeRequest(items)
    }

    /** Launches the next chunk of [req], or finishes it when none is left. */
    internal fun launchNext(req: ChunkedRequest) {
        if (pending.request !== req) return
        if (req.next >= req.chunks.size) {
            finish(req)
            return
        }
        val sender = try {
            build(req.kind, req.chunks[req.next])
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
        pending.request?.let {
            advance(it, approved)
            return
        }
        // The dialog was open when Android ended the process: pick the request up again.
        val saved = pending.restored ?: return
        pending.restored = null
        scope.launch {
            val req = revive(saved) ?: return@launch
            pending.request = req
            advance(req, approved)
        }
    }

    private fun advance(req: ChunkedRequest, approved: Boolean) {
        if (approved) {
            req.next++
            launchNext(req)
        } else {
            finish(req)
        }
    }

    private fun finish(req: ChunkedRequest) {
        if (pending.request === req) pending.request = null
        discard(req.file)
        val applied = req.applied
        if (applied.isNotEmpty()) scope.launch { approved(req.kind, applied, req.total, req.onDone) }
    }

    private fun discard(file: File) {
        scope.launch(Dispatchers.IO) { file.delete() }
    }

    /**
     * Rebuilds a request saved before process death, with the same chunks. Items are looked up in
     * the library again; a move or rename skips items it can't find (it needs their names and folders).
     */
    private suspend fun revive(saved: SavedRequest): ChunkedRequest? {
        val entries = withContext(Dispatchers.IO) { runCatching { RequestFile.decode(saved.file.readText()) }.getOrNull() }
        if (entries.isNullOrEmpty()) {
            discard(saved.file)
            return null
        }
        val known = HashMap<Long, MediaItem>()
        // Bounded like the trash lookup: a library that never loads must not hold the request forever.
        // Kinds that need no details go on with stubs; the others skip what they can't find.
        withTimeoutOrNull(10_000) { repo.media.filterNotNull().first() }?.associateByTo(known) { it.id }
        if (saved.kind == RequestKind.Restore || saved.kind == RequestKind.Untrash || saved.kind == RequestKind.Delete) {
            withTimeoutOrNull(5_000) { repo.trash.filterNotNull().first() }?.associateByTo(known) { it.id }
        }
        val chunks = entries.chunked(MAX_PER_REQUEST).map { chunk ->
            chunk.mapNotNull { (id, video) ->
                known[id] ?: if (saved.kind.needsDetails) null else MediaItem.stub(id, video)
            }
        }
        return ChunkedRequest(saved.kind, chunks, saved.total, {}, saved.file).also { it.next = saved.next }
    }

    /** What happens once Android applied (or, for moves and renames, allowed) the change to [applied]. */
    private suspend fun approved(kind: RequestKind, applied: List<MediaItem>, total: Int, onDone: () -> Unit) {
        when (kind) {
            RequestKind.Trash -> {
                onDone()
                val result = snackbar.showSnackbar(
                    count(applied.size, total, "moved to trash", "items moved to trash"),
                    actionLabel = "Undo",
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) request(applied, RequestKind.Untrash)
            }
            RequestKind.Untrash -> focus(applied.first().id)
            RequestKind.Restore -> {
                onDone()
                snackbar.showSnackbar(count(applied.size, total, "restored", "items restored"))
            }
            RequestKind.Delete -> {
                onDone()
                snackbar.showSnackbar(count(applied.size, total, "deleted", "items deleted"))
            }
            is RequestKind.Favorite -> {
                onDone()
                if (applied.size < total) {
                    snackbar.showSnackbar("${applied.size} of $total items ${if (kind.on) "added to" else "removed from"} Favorites")
                } else if (total > 1) {
                    snackbar.showSnackbar(if (kind.on) "Added to Favorites" else "Removed from Favorites")
                }
            }
            is RequestKind.Move -> {
                onDone()
                // Items Android didn't approve (the user stopped part way) count as not moved.
                runFileOp(applied, kind.relativePath, move = true, total = total)
            }
            is RequestKind.Rename -> {
                renameOutcome(kind.name, repo.rename(applied.first(), kind.name))?.let { snackbar.showSnackbar(it) }
            }
        }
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

    fun trash(items: List<MediaItem>, onDone: () -> Unit = {}) = request(items, RequestKind.Trash, onDone)

    fun restore(items: List<MediaItem>, onDone: () -> Unit = {}) = request(items, RequestKind.Restore, onDone)

    fun deleteForever(items: List<MediaItem>, onDone: () -> Unit = {}) = request(items, RequestKind.Delete, onDone)

    fun setFavorite(items: List<MediaItem>, favorite: Boolean, onDone: () -> Unit = {}) =
        request(items, RequestKind.Favorite(favorite), onDone)

    fun moveTo(items: List<MediaItem>, relativePath: String, onDone: () -> Unit = {}) {
        // A move into Download/ is a copy plus a delete. Without location access the copies would
        // lose where the photos were taken, and the originals, which still know, would be deleted.
        if (Originals.moveWouldLoseLocation(context, items, relativePath)) {
            scope.launch {
                snackbar.showSnackbar(
                    "Moving into ${folderName(relativePath)} would erase where photos were taken. " +
                        "Copy them instead, or allow Gallery to access photo locations in app settings.",
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
            }
            return
        }
        request(items, RequestKind.Move(relativePath), onDone)
    }

    fun copyTo(items: List<MediaItem>, relativePath: String) {
        if (items.isEmpty()) return
        scope.launch { runFileOp(items, relativePath, move = false, total = items.size) }
    }

    /**
     * Copies or moves in a foreground worker, so a big selection carries on when the app is left.
     * Reports the outcome here while the app is open; the worker posts a notification otherwise.
     */
    private suspend fun runFileOp(items: List<MediaItem>, relativePath: String, move: Boolean, total: Int) {
        val id = runCatching { FileOpWorker.enqueue(context, items, relativePath, move) }.getOrElse {
            Log.w(TAG, "Couldn't start the file operation", it)
            snackbar.showSnackbar(if (move) "Couldn't move" else "Couldn't copy")
            return
        }
        val info = WorkManager.getInstance(context).getWorkInfoByIdFlow(id)
            .filterNotNull()
            .first { it.state.isFinished }
        val verb = if (move) "move" else "copy"
        when (info.state) {
            WorkInfo.State.SUCCEEDED -> {
                // A move into Download/ makes a new item: let an open viewer follow it.
                info.outputData.getLong(FileOpWorker.KEY_NEW_ID, -1).takeIf { it > 0 }?.let(focus)
                val ok = info.outputData.getInt(FileOpWorker.KEY_OK, 0)
                snackbar.showSnackbar(result(ok, total, if (move) "moved" else "copied", verb, relativePath))
            }
            WorkInfo.State.FAILED -> snackbar.showSnackbar(
                info.outputData.getString(FileOpWorker.KEY_ERROR) ?: "Couldn't $verb to ${folderName(relativePath)}"
            )
            // Cancelled. A run that never started copied nothing; otherwise the worker says how far it got.
            else -> {
                val ok = if (info.runAttemptCount == 0) 0 else FileOpWorker.awaitStopped(id)
                snackbar.showSnackbar(FileOpWorker.stoppedMessage(move, ok, total))
            }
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
        nameError(newBaseName)?.let {
            message(it)
            return
        }
        val name = withoutExtension(cleanFileName(newBaseName), item.extension)
        if (name.isEmpty() || name == item.baseName) return
        request(listOf(item), RequestKind.Rename(name))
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
            deleteEmptyZip(target)
            message("Zip cancelled: select the photos again")
            return
        }
        val name = displayName(target) ?: ArchiveWorker.suggestedName(items)
        val id = runCatching { ArchiveWorker.enqueue(context, target, name, items) }.getOrElse {
            Log.w(TAG, "Couldn't start the zip", it)
            deleteEmptyZip(target)
            message("Couldn't create the zip file. Your storage may be full.")
            return
        }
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

    private fun deleteEmptyZip(target: Uri) {
        scope.launch(Dispatchers.IO) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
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

    /** [text] with an Undo button; [onUndo] runs when it is tapped. */
    fun messageWithUndo(text: String, onUndo: () -> Unit) {
        scope.launch {
            val result = snackbar.showSnackbar(text, actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) onUndo()
        }
    }

    companion object {
        private const val TAG = "MediaActions"
        const val MAX_SHARE = 500

        /** MediaProvider refuses trash/delete/favorite/write requests for more items than this. */
        const val MAX_PER_REQUEST = 2000

        /**
         * A file or folder name MediaStore accepts and shows: no path or reserved characters, no
         * leading dot (a hidden file or folder that would vanish from every gallery) and no trailing
         * one ("photo." would be saved as "photo..jpg"; Windows drops it when the file is copied over).
         */
        fun cleanFileName(raw: String): String =
            raw.replace(RESERVED, "").trim().trim('.').trim()

        /**
         * Longest name the user may type, in UTF-8 bytes. Android allows 255 per file or folder name;
         * the rest is room for the extension and the " (12)" MediaStore adds when a name is taken.
         * Longer names would be cut short by MediaStore with a "…" in the middle.
         */
        const val MAX_NAME_BYTES = 200

        /** Why [raw] can't be used as a file or folder name; null when it can. */
        fun nameError(raw: String): String? {
            val name = cleanFileName(raw)
            return when {
                name.isEmpty() -> "Use letters or numbers"
                // Said, not silently dropped: "a/b" would otherwise become "ab" without a word.
                RESERVED.containsMatchIn(raw) -> "Can't use \\ / : * ? \" < > |"
                name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES -> "Name is too long"
                else -> null
            }
        }

        private val RESERVED = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

        /**
         * [name] without a typed extension the file keeps anyway: the extension is added back on
         * rename, so "trip.jpg" for a JPEG would become "trip.jpg.jpg". "jpeg" and "jpg" are one type.
         */
        fun withoutExtension(name: String, extension: String): String {
            if (extension.isEmpty()) return name
            val typed = name.substringAfterLast('.', "").lowercase()
            if (typed.isEmpty() || name.length == typed.length + 1) return name
            val ext = extension.lowercase()
            val same = typed == ext || (typed in JPEG && ext in JPEG)
            return if (same) name.dropLast(typed.length + 1).trimEnd() else name
        }

        private val JPEG = setOf("jpg", "jpeg")

        /**
         * What to tell the user after renaming to [name] produced [saved] (the full file name, or
         * null when the rename failed). Null when it worked as asked.
         */
        fun renameOutcome(name: String, saved: String?): String? {
            if (saved == null) return "Couldn't rename"
            val base = saved.substringBeforeLast('.')
            return when {
                base == name -> null
                // MediaStore picks "name (1)" when the name is taken in that folder.
                Regex("${Regex.escape(name)} \\(\\d+\\)").matches(base) -> "\"$name\" is taken here. Renamed to $saved"
                else -> "Renamed to $saved"
            }
        }

        /**
         * Only content:// links can be passed to other apps; a file:// one makes Android throw
         * FileUriExposedException. Gallery opens no file:// links itself (see acceptsUri), so this
         * only guards against one turning up some other way.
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
    val pending = rememberSaveable(saver = Pending.Saver) { Pending() }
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
