package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.MediaDetailsReader
import dev.yuuge7.gallery.data.Memories
import dev.yuuge7.gallery.data.search.SearchMatcher
import dev.yuuge7.gallery.ui.editor.CropHandle
import dev.yuuge7.gallery.ui.editor.CropMath
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

class SearchAndMemoriesTest {
    private val matcher = SearchMatcher(UTC, Locale.US)

    private val items = listOf(
        item(1, LocalDateTime.of(2024, 6, 3, 10, 0), name = "beach_day.jpg"),
        item(2, LocalDateTime.of(2023, 6, 3, 10, 0), bucket = "Screenshots", path = "Pictures/Screenshots/"),
        item(3, LocalDateTime.of(2024, 1, 9, 10, 0), video = true),
        item(4, LocalDateTime.of(2022, 12, 5, 10, 0), favorite = true),
    )

    @Test
    fun searchByMonthYearKindAndLabel() {
        val labels = mapOf(4L to listOf("Dog", "Grass"))
        assertEquals(listOf(1L, 2L), matcher.search(items, "june", labels).map { it.id })
        assertEquals(listOf(1L), matcher.search(items, "june 2024", labels).map { it.id })
        assertEquals(listOf(3L), matcher.search(items, "videos", labels).map { it.id })
        assertEquals(listOf(2L), matcher.search(items, "screenshot", labels).map { it.id })
        assertEquals(listOf(4L), matcher.search(items, "dog", labels).map { it.id })
        assertEquals(listOf(4L), matcher.search(items, "favorites", labels).map { it.id })
        assertEquals(listOf(1L), matcher.search(items, "beach", labels).map { it.id })
        assertTrue(matcher.search(items, "   ", labels).isEmpty())
    }

    @Test
    fun onThisDayGroupsEarlierYearsNearToday() {
        val today = LocalDate.of(2026, 12, 7)
        val memories = Memories.build(items, today, UTC)
        // Item 4 (Dec 5, 2022) is within the window; the screenshot is excluded anyway.
        assertEquals(listOf("4 years ago"), memories.map { it.title })
        assertEquals(listOf(4L), memories.single().items.map { it.id })
    }

    @Test
    fun parsesIso6709Location() {
        assertEquals(37.4219 to -122.084, MediaDetailsReader.parseIso6709("+37.4219-122.0840/"))
        assertEquals(null, MediaDetailsReader.parseIso6709(""))
    }

    @Test
    fun lockedCornerDragKeepsRatioInsideImage() {
        val start = CropMath.fit(1f)
        val r = CropMath.drag(start, CropHandle.BottomRight, 0.5f, 0f, 1f)
        assertEquals(r.width, r.height, 1e-4f)
        assertTrue(r.right <= 1f && r.bottom <= 1f)
    }

    @Test
    fun rotatingCropFourTimesIsIdentity() {
        val r = Rect(0.1f, 0.2f, 0.6f, 0.9f)
        var x = r
        repeat(4) { x = CropMath.rotateClockwise(x) }
        assertEquals(r.left, x.left, 1e-6f)
        assertEquals(r.top, x.top, 1e-6f)
        assertEquals(r.right, x.right, 1e-6f)
        assertEquals(r.bottom, x.bottom, 1e-6f)
    }
}
