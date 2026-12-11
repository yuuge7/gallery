package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.CaptureExif
import dev.yuuge7.gallery.data.faces.PeopleCounts
import dev.yuuge7.gallery.data.faces.PersonRow
import dev.yuuge7.gallery.data.search.SearchMatcher
import dev.yuuge7.gallery.ui.common.RequestKind
import dev.yuuge7.gallery.ui.grid.columnsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class AuditRound4Test {
    private val at = LocalDateTime.of(2026, 12, 1, 10, 0)

    @Test
    fun widerWindowsGetMoreColumnsOfTheSameSize() {
        assertEquals(3, columnsFor(3, 411f)) // phone, upright
        assertEquals(3, columnsFor(3, 360f)) // small phone: never fewer than asked for
        assertEquals(6, columnsFor(3, 914f)) // the same phone turned sideways
        assertEquals(4, columnsFor(2, 914f)) // Collections
        assertEquals(3, columnsFor(3, 0f)) // width not known yet
    }

    private fun person(name: String?, count: Int, hidden: Boolean = false) =
        PersonRow(1, name, hidden, photoCount = count, coverMediaId = null, left = null, top = null, right = null, bottom = null)

    @Test
    fun namedPeopleStayListedWithFewPhotos() {
        assertTrue(PeopleCounts.isShown(person(null, 5)))
        assertFalse(PeopleCounts.isShown(person(null, 4)))
        // A name the user gave stays reachable after some of the photos are deleted.
        assertTrue(PeopleCounts.isShown(person("Anna", 1)))
        // ...but not once none is left, and never while hidden.
        assertFalse(PeopleCounts.isShown(person("Anna", 0)))
        assertFalse(PeopleCounts.isShown(person("Anna", 9, hidden = true)))
    }

    @Test
    fun movesAndRenamesOfGalleryOwnFilesNeedNoConfirmation() {
        val own = item(1, at).copy(ownedByApp = true)
        val other = item(2, at)
        assertTrue(RequestKind.skipsConfirmation(RequestKind.Rename("x"), listOf(own)))
        assertTrue(RequestKind.skipsConfirmation(RequestKind.Move("Pictures/"), listOf(own, own.copy(id = 3))))
        // One file of another app in the selection: Android must still be asked.
        assertFalse(RequestKind.skipsConfirmation(RequestKind.Move("Pictures/"), listOf(own, other)))
        // Trash, delete and favorites always go through Android's request.
        assertFalse(RequestKind.skipsConfirmation(RequestKind.Trash, listOf(own)))
        assertFalse(RequestKind.skipsConfirmation(RequestKind.Delete, listOf(own)))
        assertFalse(RequestKind.skipsConfirmation(RequestKind.Favorite(true), listOf(own)))
        assertFalse(RequestKind.skipsConfirmation(RequestKind.Rename("x"), emptyList()))
    }

    @Test
    fun kindWordThatNamesAFolderFindsTheFolder() {
        val matcher = SearchMatcher(UTC, Locale.US)
        val items = listOf(
            item(1, at, bucket = "Pictures", path = "Pictures/"),
            item(2, at), // a photo in Camera
            item(3, at, video = true),
        )
        // There is a folder called Pictures: "pictures" means it, not every photo.
        assertEquals(listOf(1L), matcher.search(items, "pictures", emptyMap()).map { it.id })
        // No folder called Photos: "photos" still means every photo.
        assertEquals(listOf(1L, 2L), matcher.search(items, "photos", emptyMap()).map { it.id })
        assertEquals(listOf(3L), matcher.search(items, "videos", emptyMap()).map { it.id })
    }

    @Test
    fun captureTimeComesFromExifWithOrWithoutOffset() {
        val zone = ZoneId.of("Europe/Bucharest")
        val local = ZonedDateTime.of(2025, 6, 1, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(local, CaptureExif.captureTime("2025:06:01 10:00:00", null, zone))
        val utc = ZonedDateTime.of(2025, 6, 1, 10, 0, 0, 0, UTC).toInstant().toEpochMilli()
        assertEquals(utc, CaptureExif.captureTime("2025:06:01 10:00:00", "+00:00", zone))
        assertNull(CaptureExif.captureTime("0000:00:00 00:00:00", null, zone))
        assertNull(CaptureExif.captureTime(null, "+02:00", zone))
        // A broken offset falls back to the zone instead of losing the date.
        assertEquals(local, CaptureExif.captureTime("2025:06:01 10:00:00", "garbage", zone))
    }
}
