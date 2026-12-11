package dev.yuuge7.gallery.data

import android.graphics.Bitmap
import android.net.Uri
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options

/**
 * Coil model for a grid thumbnail. Served by MediaStore's own thumbnail cache
 * (ContentResolver.loadThumbnail), which is far cheaper than decoding the original.
 */
data class MediaThumb(
    val uri: Uri,
    val px: Int = THUMB_PX,
    /** File modification time, so a file changed in place gets a fresh thumbnail, not the cached one. */
    val version: Long = 0,
)

fun MediaItem.thumb(px: Int = THUMB_PX) = MediaThumb(uri, px, dateModified)

/** One size everywhere, so the viewer's placeholder and open animation hit the grid's cache. */
const val THUMB_PX = 384

class MediaThumbnailFetcher(
    private val data: MediaThumb,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bitmap = options.context.contentResolver
            .loadThumbnail(data.uri, android.util.Size(data.px, data.px), null)
        return ImageFetchResult(
            image = bitmap.asImage(),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<MediaThumb> {
        override fun create(data: MediaThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaThumbnailFetcher(data, options)
    }
}

class MediaThumbnailKeyer : Keyer<MediaThumb> {
    override fun key(data: MediaThumb, options: Options): String = "thumb:${data.uri}:${data.px}:${data.version}"
}

/** A face cropped out of its photo's MediaStore thumbnail, for round avatars. Box is normalized. */
data class FaceThumb(
    val uri: Uri,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** File modification time, so an edited photo's face is cropped again (see [MediaThumb.version]). */
    val version: Long = 0,
)

class FaceThumbFetcher(
    private val data: FaceThumb,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val src = options.context.contentResolver
            .loadThumbnail(data.uri, android.util.Size(FACE_SOURCE_PX, FACE_SOURCE_PX), null)
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        // A loose square around the face, like a portrait. Near an edge the square shrinks
        // (down to the face itself) rather than sliding over, so the face stays centred.
        val face = maxOf((data.right - data.left) * w, (data.bottom - data.top) * h)
        val cx = (data.left + data.right) / 2 * w
        val cy = (data.top + data.bottom) / 2 * h
        val room = 2 * minOf(cx, w - cx, cy, h - cy)
        val side = minOf(face * 1.6f, maxOf(room, face))
            .coerceAtMost(minOf(w, h)).coerceAtLeast(1f)
        val x = (cx - side / 2).coerceIn(0f, w - side).toInt()
        val y = (cy - side / 2).coerceIn(0f, h - side).toInt()
        val s = side.toInt().coerceAtMost(minOf(src.width - x, src.height - y)).coerceAtLeast(1)
        val crop = Bitmap.createBitmap(src, x, y, s, s)
        // createBitmap returns the source itself when the crop covers all of it.
        if (crop !== src) src.recycle()
        return ImageFetchResult(image = crop.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<FaceThumb> {
        override fun create(data: FaceThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            FaceThumbFetcher(data, options)
    }
}

class FaceThumbKeyer : Keyer<FaceThumb> {
    override fun key(data: FaceThumb, options: Options): String =
        "face:${data.uri}:${data.left}:${data.top}:${data.right}:${data.bottom}:${data.version}"
}

private const val FACE_SOURCE_PX = 512
