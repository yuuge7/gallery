package dev.yuuge7.gallery

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.yuuge7.gallery.data.MediaItem
import java.io.File

/**
 * Shows one photo or video another app asked us to open (ACTION_VIEW). Runs in its own task
 * (taskAffinity="" in the manifest), so it never piles up on top of the library: launching
 * Gallery afterwards opens the library, not a stale viewer.
 */
class ExternalViewerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Reading the file can be slow (a cloud provider may download it first): never on the main
        // thread. The screen stays black until it is known what to show.
        lifecycleScope.launch {
            val item = withContext(Dispatchers.IO) { externalItem(this@ExternalViewerActivity, intent) }
            if (item == null) {
                Toast.makeText(this@ExternalViewerActivity, "Can't open this file", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                setGalleryContent(external = item)
            }
        }
    }
}

private const val TAG = "ExternalViewer"

/** The item behind a VIEW intent, or null when there is none or it can't be read. */
internal fun externalItem(context: Context, intent: Intent?): MediaItem? {
    if (intent?.action != Intent.ACTION_VIEW) return null
    val uri = intent.data ?: return null
    if (isPrivateFile(context, uri)) {
        Log.w(TAG, "Refusing to open a file in Gallery's private storage: $uri")
        return null
    }
    val resolver = context.contentResolver
    val mime = intent.type ?: runCatching { resolver.getType(uri) }.getOrNull() ?: "image/*"
    val isVideo = mime.startsWith("video")

    var width = 0
    var height = 0
    val readable = runCatching {
        if (isVideo) {
            resolver.openFileDescriptor(uri, "r")!!.close()
        } else {
            resolver.openInputStream(uri)!!.use {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(it, null, opts)
                width = opts.outWidth
                height = opts.outHeight
            }
            check(width > 0 && height > 0) { "Not a decodable image" }
        }
    }.onFailure { Log.w(TAG, "Can't read $uri", it) }.isSuccess
    if (!readable) return null

    var name = uri.lastPathSegment ?: "Photo"
    var size = 0L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                if (!it.isNull(0)) name = it.getString(0)
                if (!it.isNull(1)) size = it.getLong(1)
            }
        }
    }
    return MediaItem(
        id = -1,
        displayName = name,
        mimeType = mime,
        // 0 = unknown; the details sheet then leaves the date out instead of showing "now".
        dateTaken = captureTime(context, uri),
        dateAdded = 0,
        dateModified = 0,
        size = size,
        width = width,
        height = height,
        orientation = 0,
        durationMs = 0,
        bucketId = -1,
        bucketName = "",
        relativePath = "",
        isFavorite = false,
        isVideo = isVideo,
        externalUri = uri.toString(),
    )
}

/** Capture (or else modification) time when the provider is MediaStore; 0 otherwise. */
private fun captureTime(context: Context, uri: Uri): Long {
    if (uri.authority != MediaStore.AUTHORITY) return 0
    return runCatching {
        context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED), null, null, null
        )?.use { c ->
            if (!c.moveToFirst()) return@use 0L
            val taken = if (c.isNull(0)) 0L else c.getLong(0)
            val modifiedSec = if (c.isNull(1)) 0L else c.getLong(1)
            taken.takeIf { it > 0 } ?: (modifiedSec * 1000)
        } ?: 0L
    }.getOrDefault(0L)
}

/**
 * A file:// link into Gallery's own private folders (its databases, caches). Any app may send a
 * VIEW intent, but only Gallery can read those files: never open them on another app's behalf.
 */
internal fun isPrivateFile(context: Context, uri: Uri): Boolean {
    if (uri.scheme != ContentResolver.SCHEME_FILE) return false
    val path = uri.path ?: return true
    val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return true
    val privateDirs = listOfNotNull(
        context.dataDir,
        context.createDeviceProtectedStorageContext().dataDir,
        context.externalCacheDir?.parentFile,
    ).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
    return privateDirs.any { dir -> file == dir || file.startsWith(dir) }
}
