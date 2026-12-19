package dev.yuuge7.gallery.data

import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

@Immutable
data class Memory(
    val key: String,
    val title: String,
    val items: List<MediaItem>,
) {
    val cover: MediaItem get() = items.first()
}

object Memories {
    private const val WINDOW_DAYS = 3
    private const val MAX_ITEMS = 20

    /**
     * "N years ago" memories from photos taken within a few days of today's date in
     * earlier years, plus a "Recent highlights" reel when the last two weeks were busy.
     */
    fun build(items: List<MediaItem>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<Memory> {
        val photos = items.filter { !it.isVideo && !it.isScreenshot }
        val byYearsAgo = HashMap<Int, MutableList<MediaItem>>()
        val recent = ArrayList<MediaItem>()
        for (item in photos) {
            val date = Instant.ofEpochMilli(item.dateTaken).atZone(zone).toLocalDate()
            yearsAgo(date, today)?.let { byYearsAgo.getOrPut(it) { ArrayList() } += item }
            val age = ChronoUnit.DAYS.between(date, today)
            if (age in 1..14) recent += item
        }
        val memories = byYearsAgo.entries
            .sortedBy { it.key }
            .map { (years, list) ->
                Memory(
                    key = "otd-${today.year - years}",
                    title = if (years == 1) "1 year ago" else "$years years ago",
                    items = pick(list.sortedBy { it.dateTaken }),
                )
            }
            .toMutableList()
        if (recent.size >= 8) {
            memories.add(
                0,
                Memory("recent", "Recent highlights", pick(recent.sortedBy { it.dateTaken }))
            )
        }
        return memories
    }

    /**
     * Which anniversary of [date] is within [WINDOW_DAYS] of [today], or null when none is. Around New
     * Year it can differ from the difference of the years: Dec 31 is one day before Jan 1, not a year.
     */
    private fun yearsAgo(date: LocalDate, today: LocalDate): Int? {
        val years = today.year - date.year
        return (maxOf(1, years - 1)..years + 1).firstOrNull {
            abs(ChronoUnit.DAYS.between(date.plusYears(it.toLong()), today)) <= WINDOW_DAYS
        }
    }

    /** Evenly spaced picks keep a memory short without losing its start and end. */
    private fun pick(list: List<MediaItem>): List<MediaItem> {
        if (list.size <= MAX_ITEMS) return list
        return List(MAX_ITEMS) { list[it * (list.size - 1) / (MAX_ITEMS - 1)] }
    }
}
