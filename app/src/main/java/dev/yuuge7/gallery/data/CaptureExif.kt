package dev.yuuge7.gallery.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * What to write into a new copy's EXIF before it is published, so MediaStore reads the right capture
 * time back. MediaStore ignores an EXIF time without a zone offset when it is more than a day from the
 * file's mtime, and a fresh copy's mtime is now.
 */
object CaptureExif {
    /** [dateTimeOriginal] null means: keep the one the file has, only add [offset]. */
    data class Write(val dateTimeOriginal: String?, val offset: String)

    private val DATE = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss")
    private val OFFSET = DateTimeFormatter.ofPattern("xxx")
    private val SHAPE = Regex("""\d{4}:\d{2}:\d{2} \d{2}:\d{2}:\d{2}""")

    /**
     * - A valid capture time with an offset is complete: nothing to write.
     * - A valid capture time without one is kept as it is; it gets the offset [zone] had at that
     *   local time. Replacing it would lose the real date when the library showed a fallback (the
     *   file's modified time) because MediaStore had dropped it.
     * - A missing or unreadable one ("0000:00:00 00:00:00") is replaced by [dateTaken], the time the
     *   original is shown with; nothing is written when that is unknown too.
     */
    /**
     * The capture time an EXIF DateTimeOriginal (and OffsetTimeOriginal, when present) stands for, in
     * epoch millis. Without an offset the time is read in [zone], as cameras write local time.
     * Null when missing or unreadable ("0000:00:00 00:00:00").
     */
    fun captureTime(original: String?, offset: String?, zone: ZoneId): Long? {
        val local = original?.trim()?.takeIf { SHAPE.matches(it) }
            ?.let { runCatching { LocalDateTime.parse(it, DATE) }.getOrNull() } ?: return null
        val at = offset?.trim()?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }
            ?.let { local.atOffset(it).toInstant() }
            ?: local.atZone(zone).toInstant()
        return at.toEpochMilli()
    }

    fun plan(original: String?, hasOffset: Boolean, dateTaken: Long, zone: ZoneId): Write? {
        val local = original?.trim()?.takeIf { SHAPE.matches(it) }
            ?.let { runCatching { LocalDateTime.parse(it, DATE) }.getOrNull() }
        if (local != null) {
            return if (hasOffset) null else Write(null, OFFSET.format(local.atZone(zone)))
        }
        if (dateTaken <= 0) return null
        val at = Instant.ofEpochMilli(dateTaken).atZone(zone)
        return Write(DATE.format(at), OFFSET.format(at))
    }
}
