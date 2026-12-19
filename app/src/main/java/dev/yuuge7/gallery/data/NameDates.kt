package dev.yuuge7.gallery.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * The capture time a file name carries, for photos and videos with none in their metadata.
 *
 * Phones and apps name files after when they were made: "IMG_20190512_143015.jpg",
 * "VID_20190512_143015.mp4", "PXL_20210101_101010123.jpg", "20190512_143015.jpg",
 * "Screenshot_2019-05-12-14-30-15-123_com.app.png", "IMG-20190512-WA0003.jpg" (date only),
 * "photo_2019-05-12_14-30-15.jpg", "FB_IMG_1557665415123.jpg" (epoch millis). After a phone change
 * the files' modified time is often the day they were copied, which is all MediaStore has for files
 * without EXIF (messaging apps strip it), so the name is the best record left.
 */
object NameDates {
    // A date not glued to digits before it (same separator, if any, between its parts), then
    // optionally a time right after it. Digits after a time are fine (milliseconds).
    private val DATE_TIME = Regex(
        """(?<!\d)((?:19|20)\d{2})([-_.]?)(0[1-9]|1[0-2])\2(0[1-9]|[12]\d|3[01])""" +
            """(?:[-_ T.]?([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d))?"""
    )
    private val EPOCH_MS = Regex("""(?<!\d)(1[0-9]{12})(?!\d)""")

    // Before digital cameras were common in phones, a "date" in a name is more likely a number.
    private val EARLIEST = LocalDate.of(1995, 1, 1)

    /** Epoch millis, or null when [name] holds no believable date (none, or one after [now]). */
    fun parse(name: String, zone: ZoneId, now: Long = System.currentTimeMillis()): Long? {
        val base = name.substringBeforeLast('.')
        val latest = now + DAY_MS
        DATE_TIME.findAll(base).forEach { m ->
            val g = m.groupValues
            val hasTime = g[5].isNotEmpty()
            // A date-only match running into more digits is part of a longer number.
            if (!hasTime && base.getOrNull(m.range.last + 1)?.isDigit() == true) return@forEach
            val date = runCatching { LocalDate.of(g[1].toInt(), g[3].toInt(), g[4].toInt()) }.getOrNull() ?: return@forEach
            if (date.isBefore(EARLIEST)) return@forEach
            // Date only (e.g. WhatsApp): midday, so no time zone moves it to another day.
            val time = if (hasTime) LocalTime.of(g[5].toInt(), g[6].toInt(), g[7].toInt()) else LocalTime.NOON
            val at = LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
            if (at <= latest) return at
        }
        EPOCH_MS.findAll(base).forEach { m ->
            val at = m.value.toLong()
            if (at >= EARLIEST_MS && at <= latest) return at
        }
        return null
    }

    /**
     * When a library item was taken, in epoch millis: MediaStore's DATE_TAKEN ([storedMs]) when it is
     * a real capture time, else the one read from the file's EXIF ([exifMs]), else the one in its
     * [name], else its modified (or added) time. [modifiedSec] and [addedSec] are MediaStore seconds.
     *
     * A video MediaStore found no recording date in gets its file's modified time as DATE_TAKEN.
     * After a phone change that is the day it was copied over, so it counts as no date at all and
     * a date in the name ("VID_20190512_143015.mp4") wins.
     */
    fun captureTime(
        storedMs: Long,
        modifiedSec: Long,
        addedSec: Long,
        isVideo: Boolean,
        exifMs: Long?,
        name: String,
        zone: ZoneId,
        now: Long = System.currentTimeMillis(),
    ): Long {
        val fileTimeMs = (modifiedSec.takeIf { it > 0 } ?: addedSec) * 1000
        val storedIsFileTime = isVideo && modifiedSec > 0 && abs(storedMs - modifiedSec * 1000) < 1000
        if (storedMs > 0 && !storedIsFileTime) return storedMs
        return exifMs?.takeIf { it > 0 }
            ?: parse(name, zone, now)
            ?: storedMs.takeIf { it > 0 }
            ?: fileTimeMs
    }

    /** Whether [taken] is the date in [oldName] and [newName] no longer says it. */
    fun lostByRename(oldName: String, newName: String, taken: Long, zone: ZoneId): Boolean =
        parse(oldName, zone) == taken && parse(newName, zone) != taken

    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val EARLIEST_MS = 788_918_400_000L // 1995-01-01
}
