package dev.yuuge7.gallery.ui.common

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.provider.MediaStore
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
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class Pending {
    var onApproved: (suspend () -> Unit)? = null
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
) {
    private fun plural(n: Int, one: String, many: String) = if (n == 1) one else "$n $many"

    private fun request(build: () -> IntentSender, onApproved: suspend () -> Unit) {
        val sender = try {
            build()
        } catch (e: Exception) {
            scope.launch { snackbar.showSnackbar("Can't change this item") }
            return
        }
        pending.onApproved = onApproved
        launcher.launch(IntentSenderRequest.Builder(sender).build())
    }

    fun share(items: List<MediaItem>) {
        if (items.isEmpty()) return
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
        context.startActivity(Intent.createChooser(intent, null))
    }

    /** "Use as": wallpaper, contact photo and so on, offered by other apps. */
    fun useAs(item: MediaItem) {
        val intent = Intent(Intent.ACTION_ATTACH_DATA)
            .setDataAndType(item.uri, item.mimeType)
            .putExtra("mimeType", item.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Use as"))
    }

    fun trash(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        request({ repo.trashRequest(items, true) }) {
            onDone()
            val result = snackbar.showSnackbar(
                plural(items.size, "Moved to trash", "items moved to trash"),
                actionLabel = "Undo",
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                request({ repo.trashRequest(items, false) }) {}
            }
        }
    }

    fun restore(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        request({ repo.trashRequest(items, false) }) {
            onDone()
            snackbar.showSnackbar(plural(items.size, "Restored", "items restored"))
        }
    }

    fun deleteForever(items: List<MediaItem>, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        request({ repo.deleteRequest(items) }) {
            onDone()
            snackbar.showSnackbar(plural(items.size, "Deleted", "items deleted"))
        }
    }

    fun setFavorite(items: List<MediaItem>, favorite: Boolean, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        request({ repo.favoriteRequest(items, favorite) }) {
            onDone()
            if (items.size > 1) {
                snackbar.showSnackbar(if (favorite) "Added to Favorites" else "Removed from Favorites")
            }
        }
    }

    fun moveTo(items: List<MediaItem>, relativePath: String, onDone: () -> Unit = {}) {
        if (items.isEmpty()) return
        request({ repo.writeRequest(items) }) {
            val n = repo.moveTo(items, relativePath)
            onDone()
            snackbar.showSnackbar(result(n, items.size, "moved", "move", relativePath))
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
        val name = newBaseName.trim()
        if (name.isEmpty() || name == item.baseName) return
        request({ repo.writeRequest(listOf(item)) }) {
            if (!repo.rename(item, name)) snackbar.showSnackbar("Couldn't rename")
        }
    }

    fun message(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    companion object {
        fun folderName(relativePath: String) = relativePath.trimEnd('/').substringAfterLast('/')

        fun canManageMedia(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)
    }
}

val LocalMediaActions = staticCompositionLocalOf<MediaActions> { error("No MediaActions") }

@Composable
fun rememberMediaActions(repo: MediaRepository, snackbar: SnackbarHostState): MediaActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = remember { Pending() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val action = pending.onApproved
        pending.onApproved = null
        if (result.resultCode == Activity.RESULT_OK && action != null) scope.launch { action() }
    }
    return remember(launcher) { MediaActions(context, repo, scope, snackbar, launcher, pending) }
}
