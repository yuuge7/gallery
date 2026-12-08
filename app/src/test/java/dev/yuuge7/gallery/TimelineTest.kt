package dev.yuuge7.gallery

import dev.yuuge7.gallery.ui.grid.GridLevel
import dev.yuuge7.gallery.ui.grid.Grouping
import dev.yuuge7.gallery.ui.grid.HeaderEntry
import dev.yuuge7.gallery.ui.grid.MediaEntry
import dev.yuuge7.gallery.ui.grid.TimelineBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

class TimelineTest {
    private val today = LocalDate.of(2026, 12, 7)

    private val items = listOf(
        item(1, LocalDateTime.of(2026, 12, 7, 18, 0)),
        item(2, LocalDateTime.of(2026, 12, 7, 9, 0)),
        item(3, LocalDateTime.of(2026, 12, 6, 12, 0)),
        item(4, LocalDateTime.of(2026, 11, 30, 12, 0)),
        item(5, LocalDateTime.of(2025, 11, 30, 12, 0)),
    )

    @Test
    fun dayGroupingHasHeadersWithFriendlyTitles() {
        val t = TimelineBuilder.build(items, Grouping.Day, today, UTC, Locale.US)
        val headers = t.entries.filterIsInstance<HeaderEntry>()
        assertEquals(listOf("Today", "Yesterday", "Mon, Nov 30", "Sun, Nov 30, 2025"), headers.map { it.title })
        assertEquals(0 until 2, headers[0].start until headers[0].end)
        assertEquals(4, headers.last().start)
        assertEquals(5, headers.last().end)
    }

    @Test
    fun monthGroupingDropsYearForCurrentYear() {
        val t = TimelineBuilder.build(items, Grouping.Month, today, UTC, Locale.US)
        val titles = t.entries.filterIsInstance<HeaderEntry>().map { it.title }
        assertEquals(listOf("December", "November", "November 2025"), titles)
    }

    @Test
    fun mediaIndexMapsToEntryIndex() {
        val t = TimelineBuilder.build(items, Grouping.Day, today, UTC, Locale.US)
        items.indices.forEach { i ->
            val entry = t.entries[t.entryIndexOf(i)]
            assertTrue(entry is MediaEntry && entry.item.id == items[i].id)
        }
        assertEquals(2, t.mediaIndexOf(3))
        assertEquals(-1, t.mediaIndexOf(99))
    }

    @Test
    fun noneGroupingHasNoHeaders() {
        val t = TimelineBuilder.build(items, Grouping.None, today, UTC, Locale.US)
        assertEquals(items.size, t.entries.size)
    }

    @Test
    fun pinchLevelsClampAtEnds() {
        assertEquals(GridLevel.Comfortable, GridLevel.Comfortable.zoomIn())
        assertEquals(GridLevel.Compact, GridLevel.Comfortable.zoomOut())
        assertEquals(GridLevel.Month, GridLevel.Month.zoomOut())
    }
}
