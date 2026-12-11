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
        // A kind word that is also the name of a folder ("Pictures", "Videos") means that folder:
        // otherwise the folder could never be searched for by name.
        val kinds = tokens.filterTo(HashSet()) { it in KIND_WORDS }
        val folderWords = if (kinds.isEmpty()) emptySet()
        else items.asSequence().map { it.bucketName.lowercase(locale) }.filter { it in kinds }.toHashSet()
        return items.filter { matches(it, tokens, labels[it.id].orEmpty(), folderWords) }
    }

    /** [asText]: kind words to match as plain text (names, folders, labels) instead of as a kind. */
    fun matches(item: MediaItem, tokens: List<String>, labels: List<String>, asText: Set<String> = emptySet()): Boolean {
        val date = Instant.ofEpochMilli(item.dateTaken).atZone(zone)
        val month = date.month
        val monthFull = month.getDisplayName(TextStyle.FULL, locale).lowercase(locale)
        val monthShort = month.getDisplayName(TextStyle.SHORT, locale).lowercase(locale).trimEnd('.')
        val year = date.year.toString()
        val name = item.displayName.lowercase(locale)
        val folder = item.bucketName.lowercase(locale)
        val lowerLabels = labels.map { it.lowercase(locale) }

        return tokens.all { token ->
            val kind = if (token in asText) null else kindMatch(item, token)
            kind ?: (token == year ||
                token == monthFull || token == monthShort ||
                name.contains(token) ||
                folder.contains(token) ||
                lowerLabels.any { label -> label.startsWith(token) || label.split(' ').any { it.startsWith(token) } })
        }
    }

    /** Whether [item] is of the kind [token] names ("videos", "favorites"); null when it names no kind. */
    private fun kindMatch(item: MediaItem, token: String): Boolean? = when (token) {
        "video", "videos" -> item.isVideo
        "photo", "photos", "image", "images", "picture", "pictures" -> !item.isVideo
        "screenshot", "screenshots" -> item.isScreenshot
        "favorite", "favorites", "favourite", "favourites", "starred" -> item.isFavorite
        else -> null
    }

    private companion object {
        /** Words that search for a kind of item rather than for text. */
        val KIND_WORDS = setOf(
            "video", "videos", "photo", "photos", "image", "images", "picture", "pictures",
            "screenshot", "screenshots", "favorite", "favorites", "favourite", "favourites", "starred",
        )
    }
}
