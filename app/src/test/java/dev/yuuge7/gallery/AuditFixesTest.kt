package dev.yuuge7.gallery

import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.editor.EditOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditFixesTest {
    @Test
    fun cleanFileNameDropsPathAndReservedCharacters() {
        assertEquals("Trips2024", MediaActions.cleanFileName(" Trips/2024 "))
        assertEquals("ab", MediaActions.cleanFileName("a\\:*?\"<>|b"))
        assertEquals("tab", MediaActions.cleanFileName("t\u0009ab"))
    }

    @Test
    fun cleanFileNameNeverMakesHiddenOrRelativeNames() {
        assertEquals("", MediaActions.cleanFileName("."))
        assertEquals("", MediaActions.cleanFileName(".."))
        assertEquals("secret", MediaActions.cleanFileName(".secret"))
        assertEquals("a.b", MediaActions.cleanFileName("a.b"))
    }

    @Test
    fun saveDecodeSideKeepsFullSizeWhenMemoryAllows() {
        // 12 MP with 512 MB free: full size.
        assertEquals(4000, EditOps.saveDecodeSide(4000, 3000, 512L shl 20))
        // Unknown size: the old 4096 default.
        assertEquals(4096, EditOps.saveDecodeSide(0, 0, 512L shl 20))
    }

    @Test
    fun saveDecodeSideShrinksToFitTheHeap() {
        // 50 MP (8160×6120) with 128 MB free must come out smaller, and its render must fit.
        val side = EditOps.saveDecodeSide(8160, 6120, 128L shl 20)
        assertTrue(side < 8160)
        val scale = side / 8160.0
        val bytes = 8160 * scale * 6120 * scale * 4 * 2.5
        assertTrue(bytes <= 128.0 * (1 shl 20))
    }
}
