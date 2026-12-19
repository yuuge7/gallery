package dev.yuuge7.gallery.data.search

import dev.yuuge7.gallery.data.MediaItem
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Offline search: every query word must match something about the item —
 * its file or folder name, an on-device label, its month or year, or its kind. Case and accents don't
 * matter ("timisoara" finds Timişoara).
 */
class SearchMatcher(
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = Locale.getDefault(),
) {
    fun tokenize(query: String): List<String> =
        fold(query).split(Regex("""[\s,]+""")).filter { it.isNotBlank() }

    fun search(items: List<MediaItem>, query: String, labels: Map<Long, List<String>>): List<MediaItem> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return emptyList()
        // A kind word that is also the name of a folder ("Pictures", "Videos") means that folder:
        // otherwise the folder could never be searched for by name.
        val kinds = tokens.filterTo(HashSet()) { it in KIND_WORDS }
        val folderWords = if (kinds.isEmpty()) emptySet()
        else items.asSequence().map { fold(it.bucketName) }.filter { it in kinds }.toHashSet()
        return items.filter { matches(it, tokens, labels[it.id].orEmpty(), folderWords) }
    }

    /** [asText]: kind words to match as plain text (names, folders, labels) instead of as a kind. */
    fun matches(item: MediaItem, tokens: List<String>, labels: List<String>, asText: Set<String> = emptySet()): Boolean {
        val date = Instant.ofEpochMilli(item.dateTaken).atZone(zone)
        val month = date.month
        val monthFull = fold(month.getDisplayName(TextStyle.FULL, locale))
        val monthShort = fold(month.getDisplayName(TextStyle.SHORT, locale)).trimEnd('.')
        val year = date.year.toString()
        val name = fold(item.displayName)
        val folder = fold(item.bucketName)
        val foldedLabels = labels.map(::fold)

        return tokens.all { token ->
            val kind = if (token in asText) null else kindMatch(item, token)
            kind ?: (token == year ||
                token == monthFull || token == monthShort ||
                name.contains(token) ||
                folder.contains(token) ||
                foldedLabels.any { it.hasWordStarting(token) })
        }
    }

    /** Lower case without accents, so a plain keyboard can find any name. */
    private fun fold(text: String): String {
        val lower = text.lowercase(locale)
        if (lower.all { it.code < 0x80 }) return lower
        return buildString(lower.length) {
            for (c in Normalizer.normalize(lower, Normalizer.Form.NFD)) if (c !in ACCENTS) append(UNDECOMPOSED[c] ?: c)
        }
    }

    /** Words in photos keep their punctuation: "(receipt" and "#sale" start words too. */
    private fun String.hasWordStarting(token: String): Boolean {
        var at = indexOf(token)
        while (at >= 0) {
            if (at == 0 || !this[at - 1].isLetterOrDigit()) return true
            at = indexOf(token, at + 1)
        }
        return false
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
        /** Accents of Latin, Greek and Cyrillic letters. Marks of other scripts are part of the word. */
        val ACCENTS = '\u0300'..'\u036F'

        /** Letters Unicode doesn't split into a plain letter and a mark. */
        val UNDECOMPOSED = mapOf('ł' to 'l', 'đ' to 'd', 'ø' to 'o', 'ı' to 'i')

        /** Words that search for a kind of item rather than for text. */
        val KIND_WORDS = setOf(
            "video", "videos", "photo", "photos", "image", "images", "picture", "pictures",
            "screenshot", "screenshots", "favorite", "favorites", "favourite", "favourites", "starred",
        )
    }
}
