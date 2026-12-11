package dev.yuuge7.gallery.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

data class MediaDetails(
    val camera: String? = null,
    /** e.g. "ƒ/1.8 · 1/120 · 6.9mm · ISO 50" */
    val exposure: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

object MediaDetailsReader {
    suspend fun read(context: Context, item: MediaItem): MediaDetails = withContext(Dispatchers.IO) {
        runCatching { if (item.isVideo) readVideo(context, item) else readImage(context, item) }
            .getOrDefault(MediaDetails())
    }

    /** Location EXIF is redacted unless the original is requested with ACCESS_MEDIA_LOCATION. */
    private fun originalUri(context: Context, item: MediaItem) =
        if (item.externalUri == null &&
            context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) MediaStore.setRequireOriginal(item.uri) else item.uri

    private fun readImage(context: Context, item: MediaItem): MediaDetails {
        val resolver = context.contentResolver
        val stream = runCatching { resolver.openInputStream(originalUri(context, item)) }.getOrNull()
            ?: resolver.openInputStream(item.uri)
            ?: return MediaDetails()
        val exif = stream.use { ExifInterface(it) }
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        val camera = when {
            model.isNullOrBlank() -> make
            make.isNullOrBlank() || model.startsWith(make, ignoreCase = true) -> model
            else -> "$make $model"
        }
        val parts = buildList {
            exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }
                ?.let { add("ƒ/%s".format(trim(it))) }
            exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }
                ?.let { add(if (it >= 1) "${trim(it)}s" else "1/${(1 / it).roundToInt()}") }
            exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }
                ?.let { add("${trim(it)}mm") }
            exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }
                ?.let { add("ISO $it") }
        }
        val latLong = exif.latLong
        return MediaDetails(
            camera = camera,
            exposure = parts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            latitude = latLong?.get(0),
            longitude = latLong?.get(1),
        )
    }

    private fun readVideo(context: Context, item: MediaItem): MediaDetails {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, originalUri(context, item))
            val location = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            val (lat, lon) = parseIso6709(location) ?: (null to null)
            MediaDetails(latitude = lat, longitude = lon)
        } finally {
            retriever.release()
        }
    }

    /** "+37.4219-122.0840/" → (37.4219, -122.0840) */
    fun parseIso6709(value: String?): Pair<Double, Double>? {
        if (value.isNullOrBlank()) return null
        val match = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(value) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        return lat to lon
    }

    internal fun trim(v: Double): String =
        // Root locale: a comma decimal separator would survive trimEnd('.') ("5,").
        if (v == v.roundToInt().toDouble()) v.roundToInt().toString()
        else "%.2f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.')
}
