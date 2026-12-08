package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.MediaItem
import java.time.LocalDateTime
import java.time.ZoneOffset

val UTC: ZoneOffset = ZoneOffset.UTC

fun item(
    id: Long,
    taken: LocalDateTime,
    name: String = "IMG_$id.jpg",
    bucket: String = "Camera",
    path: String = "DCIM/Camera/",
    video: Boolean = false,
    favorite: Boolean = false,
) = MediaItem(
    id = id,
    displayName = name,
    mimeType = if (video) "video/mp4" else "image/jpeg",
    dateTaken = taken.toInstant(UTC).toEpochMilli(),
    dateAdded = 0,
    dateModified = 0,
    size = 0,
    width = 4000,
    height = 3000,
    orientation = 0,
    durationMs = 0,
    bucketId = bucket.hashCode().toLong(),
    bucketName = bucket,
    relativePath = path,
    isFavorite = favorite,
    isVideo = video,
)
