package dev.yuuge7.gallery

import dev.yuuge7.gallery.ui.promptBlocked
import dev.yuuge7.gallery.widget.PhotoWidgets
import dev.yuuge7.gallery.widget.WidgetShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditRound16Test {
    @Test
    fun archWidgetReachesTheBottomWhereItsCaptionGoes() {
        assertEquals(171 to 202, PhotoWidgets.frameSize(WidgetShape.Arch, 171, 202))
        // Wider than high: narrowed, the photo still goes down to the caption.
        assertEquals(120 to 120, PhotoWidgets.frameSize(WidgetShape.Arch, 300, 120))
        assertEquals(300 to 120, PhotoWidgets.frameSize(WidgetShape.Rounded, 300, 120))
        assertEquals(171 to 171, PhotoWidgets.frameSize(WidgetShape.Circle, 171, 202))
    }

    @Test
    fun aSlowPhonesSilentRefusalCountsAsBlocked() {
        assertTrue(promptBlocked(explainedBefore = false, explainedNow = false, answeredInMs = 800))
    }
}
