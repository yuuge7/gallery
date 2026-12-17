package dev.yuuge7.gallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.yuuge7.gallery.ui.grid.DatePatterns
import dev.yuuge7.gallery.ui.grid.HeaderLabels
import dev.yuuge7.gallery.ui.viewer.ZoomState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class AuditRound12Test {
    @Test
    fun headersFollowTheLanguagesOwnOrder() {
        val patterns = DatePatterns(dayThisYear = "EEE, d MMM", dayOtherYear = "EEE, d MMM yyyy")
        val labels = HeaderLabels(LocalDate.of(2026, 12, 17), Locale.US, patterns)
        assertEquals("Tue, 1 Dec", labels.day(LocalDate.of(2026, 12, 1)))
        assertEquals("Mon, 1 Dec 2025", labels.day(LocalDate.of(2025, 12, 1)))
    }

    @Test
    fun todayBecomesYesterdayTheNextDay() {
        val day = LocalDate.of(2026, 12, 17)
        assertEquals("Today", HeaderLabels(day, Locale.US).day(day))
        assertEquals("Yesterday", HeaderLabels(day.plusDays(1), Locale.US).day(day))
    }

    @Test
    fun turningThePhoneKeepsAZoomedPhotoOnScreen() {
        val zoom = ZoomState()
        // A wide photo on an upright phone, zoomed and pushed as far right as it goes.
        zoom.setLayout(Size(1000f, 2000f), 2f)
        zoom.transform(Offset(500f, 1000f), Offset.Zero, 4f)
        zoom.pan(Offset(10_000f, 0f))
        assertEquals(1500f, zoom.offset.x, 0.5f)
        // On its side the photo (2000 wide, scale 4) may move 3000; back upright only 1500 again.
        zoom.setLayout(Size(2000f, 1000f), 2f)
        zoom.pan(Offset(10_000f, 0f))
        assertEquals(3000f, zoom.offset.x, 0.5f)
        zoom.setLayout(Size(1000f, 2000f), 2f)
        assertEquals(1500f, zoom.offset.x, 0.5f)
        assertTrue(zoom.isZoomed)
    }
}
