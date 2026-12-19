package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.NameDates
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditRound15Test {
    private val name = "IMG_20230612_101500.jpg"
    private val inName = NameDates.parse(name, UTC)!!

    private fun lost(newName: String, taken: Long = inName) = NameDates.lostByRename(name, newName, taken, UTC)

    @Test
    fun aDateOnlyTheOldNameCarriedIsLostByRenaming() {
        assertTrue(lost("sunset.jpg"))
        assertTrue("another date", lost("IMG_20200101_000000.jpg"))
    }

    @Test
    fun nothingIsLostWhenTheDateIsStillInTheNameOrNeverCameFromIt() {
        assertFalse(lost("beach 20230612_101500.jpg"))
        assertFalse("dated by its metadata", lost("sunset.jpg", taken = inName + 60_000))
    }
}
