package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.CaptureExif
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CaptureExifTest {
    private val zone = ZoneId.of("Europe/Bucharest")

    /** Now-ish fallback time the library shows when MediaStore dropped the EXIF date. */
    private val fallback = LocalDateTime.of(2026, 12, 11, 11, 31, 44).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun completeCaptureTimeIsLeftAlone() {
        assertNull(CaptureExif.plan("2025:06:01 12:00:00", hasOffset = true, dateTaken = fallback, zone = zone))
    }

    @Test
    fun captureTimeWithoutOffsetIsKeptAndGetsTheOffsetOfThatDay() {
        // Summer time in June: +03:00, not the +02:00 of the December fallback.
        val plan = CaptureExif.plan("2025:06:01 12:00:00", hasOffset = false, dateTaken = fallback, zone = zone)
        assertEquals(CaptureExif.Write(null, "+03:00"), plan)
    }

    @Test
    fun missingCaptureTimeIsTheShownTime() {
        val plan = CaptureExif.plan(null, hasOffset = false, dateTaken = fallback, zone = zone)
        assertEquals(CaptureExif.Write("2026:12:11 11:31:44", "+02:00"), plan)
    }

    @Test
    fun unreadableCaptureTimeIsReplaced() {
        for (bad in listOf("0000:00:00 00:00:00", "2025-06-01 12:00:00", "    ", "garbage")) {
            val plan = CaptureExif.plan(bad, hasOffset = true, dateTaken = fallback, zone = zone)
            assertEquals(bad, CaptureExif.Write("2026:12:11 11:31:44", "+02:00"), plan)
        }
    }

    @Test
    fun nothingKnownWritesNothing() {
        assertNull(CaptureExif.plan(null, hasOffset = false, dateTaken = 0, zone = zone))
        assertNull(CaptureExif.plan("0000:00:00 00:00:00", hasOffset = false, dateTaken = 0, zone = zone))
    }
}
