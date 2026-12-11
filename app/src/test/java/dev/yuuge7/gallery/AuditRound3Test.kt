package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.faces.PeopleCounts
import dev.yuuge7.gallery.data.faces.PersonMedia
import dev.yuuge7.gallery.data.faces.PersonRow
import dev.yuuge7.gallery.data.search.SearchDatabase
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.common.RequestFile
import dev.yuuge7.gallery.ui.common.RequestKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class AuditRound3Test {
    private val at = LocalDateTime.of(2026, 12, 1, 10, 0)

    @Test
    fun namesTooLongForMediaStoreAreRefused() {
        assertEquals("Use letters or numbers", MediaActions.nameError(" ./ "))
        assertNull(MediaActions.nameError("a".repeat(MediaActions.MAX_NAME_BYTES)))
        assertEquals("Name is too long", MediaActions.nameError("a".repeat(MediaActions.MAX_NAME_BYTES + 1)))
        // Bytes, not characters: "é" takes two in UTF-8.
        assertNull(MediaActions.nameError("é".repeat(MediaActions.MAX_NAME_BYTES / 2)))
        assertEquals("Name is too long", MediaActions.nameError("é".repeat(MediaActions.MAX_NAME_BYTES / 2 + 1)))
    }

    @Test
    fun renameOutcomeTellsTakenNamesFromShortenedOnes() {
        assertEquals("Couldn't rename", MediaActions.renameOutcome("Trip", null))
        assertNull(MediaActions.renameOutcome("Trip", "Trip.jpg"))
        assertEquals("\"Trip\" is taken here. Renamed to Trip (2).jpg", MediaActions.renameOutcome("Trip", "Trip (2).jpg"))
        // Regex characters in the name are taken literally.
        assertEquals("\"a.b (x)\" is taken here. Renamed to a.b (x) (1).jpg", MediaActions.renameOutcome("a.b (x)", "a.b (x) (1).jpg"))
        assertEquals("Renamed to aaa…aaa.jpg", MediaActions.renameOutcome("a".repeat(300), "aaa…aaa.jpg"))
    }

    @Test
    fun requestKindsSurviveSavedState() {
        val kinds = listOf(
            RequestKind.Trash, RequestKind.Restore, RequestKind.Untrash, RequestKind.Delete,
            RequestKind.Favorite(true), RequestKind.Favorite(false),
            RequestKind.Move("Pictures/Trips: 2024/"), RequestKind.Rename("a:b"),
        )
        kinds.forEach { assertEquals(it, RequestKind.decode(it.encode())) }
        assertNull(RequestKind.decode("favorite:maybe"))
        assertNull(RequestKind.decode("format"))
    }

    @Test
    fun requestFileKeepsIdsOrderAndKind() {
        val items = listOf(item(5, at), item(3, at, video = true), item(9, at))
        assertEquals(listOf(5L to false, 3L to true, 9L to false), RequestFile.decode(RequestFile.encode(items)))
        assertEquals(listOf(1L to true), RequestFile.decode("1 1\n\nbroken\n"))
    }

    private fun person(id: Long, name: String? = null, count: Int = 0) =
        PersonRow(id, name, hidden = false, photoCount = count, coverMediaId = null, left = null, top = null, right = null, bottom = null)

    @Test
    fun peopleCountOnlyPhotosGalleryCanSee() {
        val rows = listOf(person(1, count = 7), person(2, "Anna", count = 2), person(3, count = 5))
        val links = listOf(
            PersonMedia(1, 10), PersonMedia(1, 11), PersonMedia(1, 12),
            PersonMedia(2, 10), PersonMedia(2, 10), // the same photo twice counts once
            PersonMedia(3, 99), // only in a photo that is in the trash, or not picked
        )
        val counted = PeopleCounts.live(rows, links, setOf(10, 11, 12))
        assertEquals(listOf(2L to 1, 1L to 3, 3L to 0), counted.map { it.id to it.photoCount })
        // Library not read yet: keep what is stored.
        assertEquals(rows, PeopleCounts.live(rows, links, null))
    }

    @Test
    fun everyDatabaseVersionAfterTheRebuiltOneHasAMigration() {
        var version = SearchDatabase.LAST_REBUILT_VERSION + 1
        for (m in SearchDatabase.MIGRATIONS) {
            assertEquals("migration starts where the previous one ended", version, m.startVersion)
            version = m.endVersion
        }
        assertEquals("migrations reach the current version", SearchDatabase.VERSION, version)
    }
}
