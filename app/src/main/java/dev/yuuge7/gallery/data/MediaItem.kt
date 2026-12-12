package dev.yuuge7.gallery.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.Immutable

/** One photo or video row from MediaStore. Pure data: no Android calls until [uri] is read. */
@Immutable
data class MediaItem(
    val id: Long,
    val displayName: String,
    val mimeType: String,
    /** Capture time in epoch millis; falls back to modified/added time when the file has none. */
    val dateTaken: Long,
    /** Epoch seconds. */
    val dateAdded: Long,
    /** Epoch seconds. */
    val dateModified: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val orientation: Int,
    val durationMs: Long,
    val bucketId: Long,
    val bucketName: String,
    val relativePath: String,
    val isFavorite: Boolean,
    val isVideo: Boolean,
    /** Epoch seconds when a trashed item is purged; 0 when not trashed. */
    val dateExpires: Long = 0,
    /** Set only for items opened from another app through a VIEW intent. */
    val externalUri: String? = null,
    /**
     * Created by Gallery itself (an edited or copied photo): it may change the file without asking
     * Android for write access first.
     */
    val ownedByApp: Boolean = false,
) {
    val uri: Uri by lazy {
        externalUri?.let(Uri::parse) ?: ContentUris.withAppendedId(
            if (isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            id
        )
    }

    private val rotated get() = orientation % 180 != 0

    /** Width as displayed, after EXIF rotation. */
    val displayWidth: Int get() = if (rotated) height else width
    val displayHeight: Int get() = if (rotated) width else height

    val aspectRatio: Float
        get() = if (displayWidth > 0 && displayHeight > 0) displayWidth.toFloat() / displayHeight else 1f

    val isScreenshot: Boolean
        get() = relativePath.contains("screenshot", ignoreCase = true) ||
            bucketName.contains("screenshot", ignoreCase = true)

    val isCamera: Boolean
        get() = relativePath.startsWith("DCIM/Camera", ignoreCase = true)

    val extension: String get() = displayName.substringAfterLast('.', "")
    val baseName: String get() = displayName.substringBeforeLast('.')

    companion object {
        /** Just enough of an item for its [uri]: for requests on items no longer in the library list. */
        fun stub(id: Long, isVideo: Boolean) = MediaItem(
            id = id, displayName = "", mimeType = "", dateTaken = 0, dateAdded = 0, dateModified = 0, size = 0,
            width = 0, height = 0, orientation = 0, durationMs = 0, bucketId = -1, bucketName = "", relativePath = "",
            isFavorite = false, isVideo = isVideo,
        )
    }
}

data class Album(
    val bucketId: Long,
    val name: String,
    val relativePath: String,
    val count: Int,
    val cover: MediaItem,
    /** Next newest items, shown instead of [cover] when it can't be decoded. */
    val fallbacks: List<MediaItem> = emptyList(),
)

/** Where a grid or viewer takes its items from. */
sealed interface MediaSource {
    val title: String

    data object Timeline : MediaSource { override val title = "Photos" }
    data class Folder(val bucketId: Long, override val title: String, val relativePath: String) : MediaSource
    data object Favorites : MediaSource { override val title = "Favorites" }
    data object Videos : MediaSource { override val title = "Videos" }
    data object Screenshots : MediaSource { override val title = "Screenshots" }
    data object RecentlyAdded : MediaSource { override val title = "Recently added" }
    data object Trash : MediaSource { override val title = "Trash" }
    /** An album the user made (see Library). */
    data class UserAlbum(val albumId: Long, override val title: String) : MediaSource
    /** Photos taken in or near one town. */
    data class Place(val name: String) : MediaSource { override val title get() = name.substringBefore(", ") }
}

fun List<MediaItem>.toAlbums(): List<Album> =
    groupBy { it.bucketId }
        .map { (id, list) -> Album(id, list[0].bucketName, list[0].relativePath, list.size, list[0], list.subList(1, minOf(list.size, 9)).toList()) }
        .sortedWith(
            compareBy<Album> {
                when {
                    it.cover.isCamera -> 0
                    it.cover.isScreenshot -> 1
                    else -> 2
                }
            }.thenByDescending { it.cover.dateTaken }
        )

fun formatDuration(ms: Long): String {
    val total = (ms + 500) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

/** [this] filtered to [filter] and ordered by [sort]. */
fun List<MediaItem>.sortedFor(sort: AlbumSort, filter: KindFilter): List<MediaItem> {
    val kept = when (filter) {
        KindFilter.All -> this
        KindFilter.Photos -> filter { !it.isVideo }
        KindFilter.Videos -> filter { it.isVideo }
    }
    return when (sort) {
        AlbumSort.Newest -> kept // the library is newest first already
        AlbumSort.Oldest -> kept.sortedWith(compareBy<MediaItem> { it.dateTaken }.thenBy { it.id })
        AlbumSort.Name -> kept.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
        AlbumSort.Largest -> kept.sortedWith(compareByDescending<MediaItem> { it.size }.thenByDescending { it.dateTaken })
    }
}
