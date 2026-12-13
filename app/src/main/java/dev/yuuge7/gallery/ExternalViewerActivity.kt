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
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.yuuge7.gallery.data.MediaItem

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

/**
 * The type to treat a VIEW link as. Senders often pass a wildcard (any image type, for a video) or a
 * generic type, so a concrete image or video type wins, the provider's (it knows the file) first.
 */
internal fun externalMime(intentType: String?, providerType: String?): String {
    fun String.concreteMedia() = (startsWith("image/") || startsWith("video/")) && !endsWith("/*")
    return providerType?.takeIf { it.concreteMedia() }
        ?: intentType?.takeIf { it.concreteMedia() }
        ?: listOfNotNull(providerType, intentType).firstOrNull { it.startsWith("image/") || it.startsWith("video/") }
        ?: "image/*"
}

/** The item behind a VIEW intent, or null when there is none or it can't be read. */
internal fun externalItem(context: Context, intent: Intent?): MediaItem? {
    if (intent?.action != Intent.ACTION_VIEW) return null
    val uri = intent.data ?: return null
    if (!acceptsUri(uri)) {
        Log.w(TAG, "Refusing to open a ${uri.scheme} link: only content:// links can be opened")
        return null
    }
    if (!senderMayRead(uri.authority, intent.flags)) {
        Log.w(TAG, "Refusing to open a link sent without a read grant")
        return null
    }
    val resolver = context.contentResolver
    val mime = externalMime(intent.type, runCatching { resolver.getType(uri) }.getOrNull())
    val isVideo = mime.startsWith("video")

    var width = 0
    var height = 0
    var orientation = 0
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
            // A portrait photo stored sideways (EXIF Orientation 6/8): the viewer's zoom and pan
            // bounds use the shown shape, not the stored one.
            orientation = runCatching {
                resolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
            }.getOrDefault(0)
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
        orientation = orientation,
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
    if (uri.authority?.substringAfterLast('@') != MediaStore.AUTHORITY) return 0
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
 * Only content:// links. A file:// path would be read with Gallery's permissions: any app could then
 * have Gallery show its private files, or photos the sending app itself isn't allowed to read. Apps
 * have sent content:// since Android 7. MediaStore links need the sender's grant too ([senderMayRead]).
 */
internal fun acceptsUri(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_CONTENT

/**
 * Whether the sender of a link from [authority] showed that it may read it. Gallery can read every
 * MediaStore photo itself, so without this check any app, even one with no permissions at all, could
 * have Gallery show any photo in the library with its place and name. Android lets an app grant
 * read access ([Intent.FLAG_GRANT_READ_URI_PERMISSION]) only to a link it can read itself, so the
 * flag is required for every link: another provider that lets Gallery in (because of its media
 * permissions, or by package) would otherwise show its files to any app, and Share would pass them on.
 * Apps share their own files through a FileProvider, which always needs the grant anyway.
 *
 * An authority may carry a user prefix ("0@media"); the check doesn't depend on the authority.
 */
internal fun senderMayRead(authority: String?, flags: Int): Boolean =
    authority != null && flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
