package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.ArchiveNames
import dev.yuuge7.gallery.data.MediaDetailsReader
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.Memories
import dev.yuuge7.gallery.data.toAlbums
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.RouteCodec
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.editor.CropMath
import dev.yuuge7.gallery.ui.editor.EditOps
import dev.yuuge7.gallery.ui.editor.EditParams
import dev.yuuge7.gallery.ui.editor.Filter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

class AuditRound2Test {
    @Test
    fun routesSurviveSavedStateIncludingOddFolderNames() {
        val routes = listOf(
            Route.Trash,
            Route.Settings,
            Route.Person(42),
            Route.Album(MediaSource.Favorites),
            Route.Album(MediaSource.RecentlyAdded),
            Route.Album(MediaSource.Folder(-7, "Trips: 2026 / Rome", "Pictures/Trips: 2026/")),
        )
        for (r in routes) assertEquals(r, RouteCodec.decode(RouteCodec.encode(r)))
        assertNull(RouteCodec.decode("album:folder:x"))
        assertNull(RouteCodec.decode("something-new"))
    }

    @Test
    fun squareCropIsExactlySquare() {
        // The 577×880 photo from the audit, turned a quarter: 880×577, then cropped square.
        val crop = CropMath.fit(1f / (880f / 577f))
        val (_, _, w, h) = EditOps.cropPixels(880, 577, crop)
        assertEquals(577, w)
        assertEquals(577, h)
    }

    @Test
    fun cropBoxStaysInsideTheImage() {
        val (l, t, w, h) = EditOps.cropPixels(100, 50, androidx.compose.ui.geometry.Rect(0.995f, 0.99f, 1f, 1f))
        assertTrue(l + w <= 100 && t + h <= 50 && w >= 1 && h >= 1)
    }

    @Test
    fun exposureNumbersIgnoreTheDecimalCommaOfTheLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.8", MediaDetailsReader.trim(1.8))
            assertEquals("5", MediaDetailsReader.trim(4.999))
            assertEquals("2", MediaDetailsReader.trim(2.0))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun bigSelectionsSplitIntoRequestsMediaStoreAccepts() {
        val ids = (1..9214).toList()
        val chunks = ids.chunked(MediaActions.MAX_PER_REQUEST)
        assertEquals(5, chunks.size)
        assertTrue(chunks.all { it.size <= 2000 })
        assertEquals(ids, chunks.flatten())
    }

    @Test
    fun zipEntryNamesAreUniqueIgnoringCaseAndHaveNoPaths() {
        assertEquals(
            listOf("IMG_1.jpg", "img_1 (2).jpg", "a_b.jpg", "file", "IMG_1 (3).jpg"),
            ArchiveNames.unique(listOf("IMG_1.jpg", "img_1.jpg", "a/b.jpg", " ", "IMG_1.jpg")),
        )
    }

    @Test
    fun albumsPutCameraFirstThenScreenshotsThenNewest() {
        val t = LocalDateTime.of(2026, 12, 1, 12, 0)
        val albums = listOf(
            item(1, t.plusDays(5), bucket = "Trips", path = "Pictures/Trips/"),
            item(2, t, bucket = "Camera", path = "DCIM/Camera/"),
            item(3, t.plusDays(1), bucket = "Screenshots", path = "Pictures/Screenshots/"),
            item(4, t.plusDays(3), bucket = "Old", path = "Pictures/Old/"),
            item(5, t.minusDays(1), bucket = "Camera", path = "DCIM/Camera/"),
        ).sortedByDescending { it.dateTaken }.toAlbums()
        assertEquals(listOf("Camera", "Screenshots", "Trips", "Old"), albums.map { it.name })
        assertEquals(2, albums[0].count)
    }

    @Test
    fun onThisDayWrapsAroundNewYear() {
        val photos = listOf(item(1, LocalDateTime.of(2024, 12, 30, 10, 0)), item(2, LocalDateTime.of(2024, 12, 20, 10, 0)))
        val memories = Memories.build(photos, LocalDate.of(2026, 1, 1), UTC)
        // 367 days: one year and two days, though the calendar years differ by two.
        assertEquals(listOf("1 year ago"), memories.map { it.title })
        assertEquals(listOf(1L), memories[0].items.map { it.id })
    }

    @Test
    fun editIdentityIgnoresNothingThatChangesPixels() {
        assertTrue(EditParams().isIdentity)
        assertTrue(EditParams(quarterTurns = 4).isIdentity)
        assertFalse(EditParams(filter = Filter.Mono).isIdentity)
        assertFalse(EditParams(flip = true).isIdentity)
    }
}
