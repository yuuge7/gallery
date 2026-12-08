package dev.yuuge7.gallery.data

import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

@Immutable
data class Memory(
    val key: String,
    val title: String,
    val subtitle: String,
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
        val todayMd = MonthDay.from(today)
        val byYear = HashMap<Int, MutableList<MediaItem>>()
        val recent = ArrayList<MediaItem>()
        for (item in photos) {
            val date = Instant.ofEpochMilli(item.dateTaken).atZone(zone).toLocalDate()
            if (date.year < today.year && dayDistance(MonthDay.from(date), todayMd, today.year) <= WINDOW_DAYS) {
                byYear.getOrPut(date.year) { ArrayList() } += item
            }
            val age = ChronoUnit.DAYS.between(date, today)
            if (age in 1..14) recent += item
        }
        val memories = byYear.entries
            .sortedByDescending { it.key }
            .map { (year, list) ->
                val years = today.year - year
                Memory(
                    key = "otd-$year",
                    title = if (years == 1) "1 year ago" else "$years years ago",
                    subtitle = year.toString(),
                    items = pick(list.sortedBy { it.dateTaken }),
                )
            }
            .toMutableList()
        if (recent.size >= 8) {
            memories.add(
                0,
                Memory("recent", "Recent highlights", "Last 2 weeks", pick(recent.sortedBy { it.dateTaken }))
            )
        }
        return memories
    }

    private fun dayDistance(a: MonthDay, b: MonthDay, year: Int): Int {
        val da = a.atYear(year).dayOfYear
        val db = b.atYear(year).dayOfYear
        val len = LocalDate.of(year, 12, 31).dayOfYear
        val d = abs(da - db)
        return minOf(d, len - d)
    }

    /** Evenly spaced picks keep a memory short without losing its start and end. */
    private fun pick(list: List<MediaItem>): List<MediaItem> {
        if (list.size <= MAX_ITEMS) return list
        val step = list.size.toFloat() / MAX_ITEMS
        return List(MAX_ITEMS) { list[(it * step).toInt()] }
    }
}
