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

    /**
     * Whether two relative paths name the same folder. Shared storage ignores case, and MediaStore
     * may store a path with or without its trailing slash.
     */
    fun sameFolder(a: String, b: String): Boolean = a.trim('/').equals(b.trim('/'), ignoreCase = true)

    /** "Movies/Trip/" → "Movies"; "DCIM/Camera/Raw/" → "DCIM/Camera"; a top-level folder → "Internal storage". */
    fun parentName(relativePath: String): String =
        relativePath.trim('/').substringBeforeLast('/', "").ifEmpty { "Internal storage" }

    /** Names more than one of [albums] has (case ignored, as shared storage does). */
    fun sharedNames(albums: List<Album>): Set<String> =
        albums.groupBy { it.name.lowercase() }.values.filter { it.size > 1 }.flatMapTo(HashSet()) { list -> list.map { it.name } }
}

/** Names for files Gallery creates. */
object FileNames {
    /** "_edited", "_edited (1)": what a saved edit or MediaStore's de-duplication added before. */
    private val EDITED_SUFFIX = Regex("""_edited(?: \(\d+\))?$""")

    /**
     * Base name of an edited copy of [baseName]. Editing a copy again gives "IMG_1_edited", not
     * "IMG_1_edited_edited"; MediaStore adds " (1)" when that name is taken.
     */
    fun editedBaseName(baseName: String): String = "${baseName.replace(EDITED_SUFFIX, "").ifEmpty { baseName }}_edited"
}
