package dev.yuuge7.gallery.data

import android.net.Uri
import android.provider.MediaStore

/**
 * Where MediaStore lets an app put a photo or video. Inserting or moving a file anywhere else
 * fails with "Primary directory X not allowed", so pickers offer only these folders.
 */
object MediaFolders {
    private const val DOWNLOAD = "Download"
    private val IMAGE_DIRS = setOf("DCIM", "Pictures", DOWNLOAD)
    private val VIDEO_DIRS = setOf("DCIM", "Movies", "Pictures", DOWNLOAD)

    /** "Pictures/Trips/" → "Pictures"; "" or "/" → "". */
    fun topDir(relativePath: String): String = relativePath.trim('/').substringBefore('/')

    fun accepts(relativePath: String, isVideo: Boolean): Boolean =
        topDir(relativePath) in (if (isVideo) VIDEO_DIRS else IMAGE_DIRS)

    fun acceptsAll(relativePath: String, items: Collection<MediaItem>): Boolean =
        items.all { accepts(relativePath, it.isVideo) }

    /** Collection to insert a new file into: Download/ only accepts rows created through Downloads. */
    fun collection(relativePath: String, isVideo: Boolean): Uri = when {
        topDir(relativePath) == DOWNLOAD -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    /**
     * The images/video tables refuse a path change to Download/ (and a write grant can't be had on
     * the generic files row), so moving there is done as copy + delete.
     */
    fun needsCopyToMove(relativePath: String): Boolean = topDir(relativePath) == DOWNLOAD
}
