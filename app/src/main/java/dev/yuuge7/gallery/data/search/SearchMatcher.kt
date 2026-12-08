package dev.yuuge7.gallery.data.search

import dev.yuuge7.gallery.data.MediaItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Offline search: every query word must match something about the item —
 * its file or folder name, an on-device label, its month or year, or its kind.
 */
class SearchMatcher(
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = Locale.getDefault(),
) {
    fun tokenize(query: String): List<String> =
        query.lowercase(locale).split(Regex("""[\s,]+""")).filter { it.isNotBlank() }

    fun search(items: List<MediaItem>, query: String, labels: Map<Long, List<String>>): List<MediaItem> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return emptyList()
        return items.filter { matches(it, tokens, labels[it.id].orEmpty()) }
    }

    fun matches(item: MediaItem, tokens: List<String>, labels: List<String>): Boolean {
        val date = Instant.ofEpochMilli(item.dateTaken).atZone(zone)
        val month = date.month
        val monthFull = month.getDisplayName(TextStyle.FULL, locale).lowercase(locale)
        val monthShort = month.getDisplayName(TextStyle.SHORT, locale).lowercase(locale).trimEnd('.')
        val year = date.year.toString()
        val name = item.displayName.lowercase(locale)
        val folder = item.bucketName.lowercase(locale)
        val lowerLabels = labels.map { it.lowercase(locale) }

        return tokens.all { token ->
            when (token) {
                "video", "videos" -> item.isVideo
                "photo", "photos", "image", "images", "picture", "pictures" -> !item.isVideo
                "screenshot", "screenshots" -> item.isScreenshot
                "favorite", "favorites", "favourite", "favourites", "starred" -> item.isFavorite
                else -> token == year ||
                    token == monthFull || token == monthShort ||
                    name.contains(token) ||
                    folder.contains(token) ||
                    lowerLabels.any { label -> label.startsWith(token) || label.split(' ').any { it.startsWith(token) } }
            }
        }
    }
}
