package dev.yuuge7.gallery

import dev.yuuge7.gallery.ui.keepOpened
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class AuditRound17Test {
    private val day = LocalDateTime.of(2023, 6, 12, 10, 0)
    private val a = item(1, day.plusHours(3), name = "harbor.jpg")
    private val b = item(2, day.plusHours(2), name = "harbor_2.jpg")
    private val c = item(3, day.plusHours(1), name = "other.jpg")

    @Test
    fun aPhotoRenamedOutOfTheSearchStaysInItsViewer() {
        // Opened on "harbor": a and b. a was renamed, so the search now finds only b.
        val renamed = a.copy(displayName = "trip.jpg")
        val library = listOf(renamed, b, c)
        assertEquals(listOf(renamed, b), keepOpened(listOf(b), library, setOf(a.id, b.id)))
    }

    @Test
    fun newMatchesJoinAndDeletedPhotosLeave() {
        // b was deleted; c now matches too (its name changed to fit the query).
        val library = listOf(a, c)
        assertEquals(listOf(a, c), keepOpened(listOf(a, c), library, setOf(a.id, b.id)))
    }

    @Test
    fun noLibraryYetKeepsTheResults() {
        assertEquals(listOf(a), keepOpened(listOf(a), null, setOf(a.id)))
        assertNull(keepOpened(null, null, setOf(a.id)))
    }
}
