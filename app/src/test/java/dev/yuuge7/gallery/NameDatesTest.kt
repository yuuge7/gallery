package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.FileOpWorker
import dev.yuuge7.gallery.data.NameDates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class NameDatesTest {
    private val zone = ZoneId.of("Europe/Bucharest")
    private val now = LocalDateTime.of(2026, 12, 12, 10, 0).atZone(zone).toInstant().toEpochMilli()

    private fun at(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0, s: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()

    private fun parse(name: String) = NameDates.parse(name, zone, now)

    @Test
    fun cameraAndAppNames() {
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("IMG_20190512_143015.jpg"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("VID_20190512_143015.mp4"))
        assertEquals(at(2021, 1, 1, 10, 10, 10), parse("PXL_20210101_101010123.jpg"))
        assertEquals(at(2021, 1, 1, 10, 10, 10), parse("PXL_20210101_101010123.MP.jpg"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("20190512_143015.jpg"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("IMG20190512143015.jpg"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("Screenshot_20190512-143015.png"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("Screenshot_2019-05-12-14-30-15-123_com.whatsapp.png"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("photo_2019-05-12_14-30-15.jpg"))
        assertEquals(at(2019, 5, 12, 14, 30, 15), parse("signal-2019-05-12-143015.jpg"))
    }

    @Test
    fun dateOnlyIsMidday() {
        assertEquals(at(2019, 5, 12), parse("IMG-20190512-WA0003.jpg"))
        assertEquals(at(2019, 5, 12), parse("VID-20190512-WA0003.mp4"))
        assertEquals(at(2019, 5, 12), parse("Screenshot 2019-05-12 at 14.30.15.png"))
    }

    @Test
    fun epochMillis() {
        assertEquals(1_557_665_415_123L, parse("FB_IMG_1557665415123.jpg"))
        assertEquals(1_557_665_415_123L, parse("1557665415123.jpg"))
    }

    @Test
    fun noDate() {
        assertNull(parse("IMG_1234.jpg"))
        assertNull(parse("DSC01234.JPG"))
        assertNull(parse("holiday.jpg"))
        assertNull(parse("20191312_101010.jpg")) // no month 13
        assertNull(parse("IMG_20290512_101010.jpg")) // in the future
        assertNull(parse("123201905121.jpg")) // inside a longer number
        assertNull(parse("12345678901234567.jpg"))
        assertNull(parse("IMG_2019-0512.jpg")) // mixed separators
    }

    @Test
    fun interruptedCopiesAreTheStartedOnesNotWrittenDown() {
        val text = FileOpWorker.DoneLog.start(10, "content://media/external/images/media/100") +
            FileOpWorker.DoneLog.line(10, true, null) +
            FileOpWorker.DoneLog.start(11, "content://media/external/images/media/101") +
            FileOpWorker.DoneLog.line(12, false, null)
        assertEquals(mapOf(11L to "content://media/external/images/media/101"), FileOpWorker.DoneLog.interrupted(text))
        // Start lines don't read as finished items.
        assertEquals(listOf(10L, 12L), FileOpWorker.DoneLog.decode(text).map { it.id })
    }

    @Test
    fun stoppedMessageSaysHowFarItGot() {
        assertEquals("Copy stopped. 100 of 300 items copied", FileOpWorker.stoppedMessage(false, 100, 300))
        assertEquals("Move stopped. Nothing was moved", FileOpWorker.stoppedMessage(true, 0, 300))
        assertEquals("Copy stopped", FileOpWorker.stoppedMessage(false, null, 300))
    }
}
