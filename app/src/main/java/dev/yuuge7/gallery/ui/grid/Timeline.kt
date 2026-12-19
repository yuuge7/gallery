package dev.yuuge7.gallery.ui.grid

import android.text.format.DateFormat
import androidx.compose.runtime.Immutable
import dev.yuuge7.gallery.data.MediaItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Grouping { Day, Month, None }

/** Pinch steps through these, like zooming the timeline in and out. */
enum class GridLevel(val columns: Int, val grouping: Grouping) {
    Comfortable(3, Grouping.Day),
    Compact(5, Grouping.Day),
    Month(7, Grouping.Month);

    fun zoomIn(): GridLevel = entries.getOrElse(ordinal - 1) { this }
    fun zoomOut(): GridLevel = entries.getOrElse(ordinal + 1) { this }
}

/** Width the column counts are meant for: a phone held upright. */
const val PHONE_WIDTH_DP = 411f

/**
 * Columns for a grid [widthDp] wide that asks for [base] on a phone held upright. Wider screens
 * (landscape, tablets, unfolded) get more columns, so cells keep about the same size instead of
 * growing until only one row fits. Never fewer than [base].
 */
fun columnsFor(base: Int, widthDp: Float): Int =
    if (widthDp <= 0f) base else maxOf(base, (widthDp * base / PHONE_WIDTH_DP).toInt())

sealed interface GridEntry {
    val key: Any
}

/** Date header covering media indices [start, end). */
@Immutable
data class HeaderEntry(override val key: String, val title: String, val start: Int, val end: Int) : GridEntry

@Immutable
data class MediaEntry(val item: MediaItem, val index: Int) : GridEntry {
    override val key: Any get() = item.id
}

@Immutable
class Timeline(
    val items: List<MediaItem>,
    val entries: List<GridEntry>,
    /** media index → entry index */
    private val entryOfMedia: IntArray,
) {
    private val indexOfId: Map<Long, Int> by lazy {
        HashMap<Long, Int>(items.size * 2).also { m -> items.forEachIndexed { i, it -> m[it.id] = i } }
    }

    fun entryIndexOf(mediaIndex: Int): Int = entryOfMedia[mediaIndex]
    fun mediaIndexOf(id: Long): Int = indexOfId[id] ?: -1

    /**
     * Entry to scroll to so media [mediaIndex] shows with its date: its header, or, when the item
     * is more than [maxRows] rows of [columns] below it (or there are no headers), the row above it.
     */
    fun revealEntryOf(mediaIndex: Int, columns: Int, maxRows: Int = 4): Int {
        val entry = entryOfMedia[mediaIndex]
        val header = (entry downTo 0).firstOrNull { entries[it] is HeaderEntry }
        return if (header != null && entry - header <= columns * maxRows) header
        else (entry - columns).coerceAtLeast(0)
    }
}

object TimelineBuilder {
    fun build(
        items: List<MediaItem>,
        grouping: Grouping,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        patterns: DatePatterns = DatePatterns(),
    ): Timeline {
        val entries = ArrayList<GridEntry>(items.size + items.size / 4 + 1)
        val entryOfMedia = IntArray(items.size)
        if (grouping == Grouping.None) {
            items.forEachIndexed { i, item ->
                entryOfMedia[i] = entries.size
                entries += MediaEntry(item, i)
            }
            return Timeline(items, entries, entryOfMedia)
        }
        val labels = HeaderLabels(today, locale, patterns)
        var groupKey: Long = Long.MIN_VALUE
        var headerAt = -1
        var groupStart = 0
        items.forEachIndexed { i, item ->
            val date = Instant.ofEpochMilli(item.dateTaken).atZone(zone).toLocalDate()
            val key = when (grouping) {
                Grouping.Day -> date.toEpochDay()
                else -> date.year * 12L + date.monthValue
            }
            if (key != groupKey) {
                if (headerAt >= 0) {
                    entries[headerAt] = (entries[headerAt] as HeaderEntry).copy(end = i)
                }
                groupKey = key
                groupStart = i
                headerAt = entries.size
                val title = if (grouping == Grouping.Day) labels.day(date) else labels.month(date)
                entries += HeaderEntry("h-$grouping-$key", title, groupStart, groupStart)
            }
            entryOfMedia[i] = entries.size
            entries += MediaEntry(item, i)
        }
        if (headerAt >= 0) {
            entries[headerAt] = (entries[headerAt] as HeaderEntry).copy(end = items.size)
        }
        return Timeline(items, entries, entryOfMedia)
    }
}

/** Date header formats, English order by default; [best] has each language's own order ("mie., 17 dec."). */
data class DatePatterns(
    val dayThisYear: String = "EEE, MMM d",
    val dayOtherYear: String = "EEE, MMM d, yyyy",
    val monthThisYear: String = "LLLL",
    val monthOtherYear: String = "LLLL yyyy",
    val scroll: String = "MMM yyyy",
) {
    companion object {
        fun best(locale: Locale) = DatePatterns(
            dayThisYear = DateFormat.getBestDateTimePattern(locale, "EEEMMMd"),
            dayOtherYear = DateFormat.getBestDateTimePattern(locale, "EEEMMMdyyyy"),
            monthOtherYear = DateFormat.getBestDateTimePattern(locale, "LLLLyyyy"),
            scroll = DateFormat.getBestDateTimePattern(locale, "MMMyyyy"),
        )
    }
}

class HeaderLabels(private val today: LocalDate, locale: Locale, patterns: DatePatterns = DatePatterns()) {
    private val dayThisYear = DateTimeFormatter.ofPattern(patterns.dayThisYear, locale)
    private val dayOtherYear = DateTimeFormatter.ofPattern(patterns.dayOtherYear, locale)
    private val monthThisYear = DateTimeFormatter.ofPattern(patterns.monthThisYear, locale)
    private val monthOtherYear = DateTimeFormatter.ofPattern(patterns.monthOtherYear, locale)

    fun day(date: LocalDate): String = when {
        date == today -> "Today"
        date == today.minusDays(1) -> "Yesterday"
        date.year == today.year -> dayThisYear.format(date)
        else -> dayOtherYear.format(date)
    }

    fun month(date: LocalDate): String =
        if (date.year == today.year) monthThisYear.format(date) else monthOtherYear.format(date)
}

fun scrollLabelFor(
    item: MediaItem,
    pattern: String,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(item.dateTaken).atZone(zone))
