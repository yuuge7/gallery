package dev.yuuge7.gallery

import androidx.compose.ui.geometry.Rect
import dev.yuuge7.gallery.data.GoneIds
import dev.yuuge7.gallery.ui.editor.CropHandle
import dev.yuuge7.gallery.ui.editor.CropMath
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditRound11Test {
    @Test
    fun aFreeCropThinnerThanTheMinimumCanStillBeDragged() {
        // A 9:16 crop of a panorama, rotated: 1 wide, 0.0625 tall, moved to the top edge.
        val thin = Rect(0f, 0f, 1f, 0.0625f)
        for (handle in CropHandle.entries) {
            for ((dx, dy) in listOf(0.01f to 0.01f, -0.01f to -0.01f, 0.5f to 0.5f, -0.5f to -0.5f)) {
                val r = CropMath.drag(thin, handle, dx, dy, ratio = null)
                assertTrue("$handle $dx $dy: $r", r.left >= 0f && r.top >= 0f && r.right <= 1f && r.bottom <= 1f)
                assertTrue("$handle $dx $dy: $r", r.right > r.left && r.bottom > r.top)
            }
        }
        // Same at the left and right edges.
        val narrow = Rect(0f, 0f, 0.05f, 1f)
        val atRight = Rect(0.95f, 0f, 1f, 1f)
        for (handle in CropHandle.entries) {
            CropMath.drag(narrow, handle, 0.01f, 0f, ratio = null)
            CropMath.drag(atRight, handle, -0.01f, 0f, ratio = null)
        }
    }

    @Test
    fun aPhotoRestoredAfterTheLibraryWasReadIsNotGone() = runBlocking {
        // 2 was in the trash when the library was read and restored before the check: MediaStore
        // still has it, so its labels and faces stay.
        var asked: List<Long>? = null
        val gone = GoneIds.find(listOf(1L, 2L, 3L), setOf(1L), { missing -> asked = missing; setOf(2L) }, { true })
        assertEquals(listOf(3L), gone)
        // Only the missing ids are looked up.
        assertEquals(listOf(2L, 3L), asked)
    }
}
