package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.MediaDetailsReader
import dev.yuuge7.gallery.data.search.SearchMatcher
import dev.yuuge7.gallery.ui.grid.scrollLabelFor
import dev.yuuge7.gallery.ui.liveItems
import dev.yuuge7.gallery.ui.promptBlocked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.Locale

class AuditRound14Test {
    private val june = LocalDateTime.of(2024, 6, 3, 10, 0)
    private val matcher = SearchMatcher(UTC, Locale.US)

    private fun finds(query: String, vararg labels: String, name: String = "a.jpg") =
        matcher.search(listOf(item(1, june, name = name)), query, mapOf(1L to labels.toList())).isNotEmpty()

    @Test
    fun wordsInPhotosAreFoundBehindPunctuation() {
        val words = "\"Welcome home\" (Receipt) #Garden Total/Amount due"
        for (query in listOf("welcome", "home", "receipt", "garden", "#garden", "amount", "total due")) {
            assertTrue(query, finds(query, words))
        }
        // Still only from the start of a word.
        assertFalse(finds("mount", words))
        assertFalse(finds("ceipt", words))
        // The first occurrence is inside a word, the second starts one.
        assertTrue(finds("art", "smart art"))
    }

    @Test
    fun accentsDoNotMatterInEitherDirection() {
        assertTrue(finds("timisoara", "Timişoara, Romania"))
        assertTrue(finds("Timișoara", "Timişoara, Romania"))
        assertTrue(finds("krakow", "Kraków, Poland"))
        assertTrue(finds("lodz", "Łódź, Poland"))
        assertTrue(finds("café", "Cafe"))
        assertTrue(finds("iasi", name = "Iași 2019.jpg"))
        // Marks of other scripts are not accents: these are two different words.
        assertFalse(finds("कल", "कुल"))
        val french = SearchMatcher(UTC, Locale.FRENCH)
        val august = listOf(item(1, LocalDateTime.of(2024, 8, 3, 10, 0)))
        assertEquals(1, french.search(august, "aout", emptyMap()).size)
        assertEquals(1, french.search(august, "août", emptyMap()).size)
    }

    @Test
    fun slowExposuresAreNotRoundedToWholeFractions() {
        assertEquals("1/120", MediaDetailsReader.exposureTime(1 / 120.0))
        assertEquals("1/4", MediaDetailsReader.exposureTime(0.25))
        assertEquals("0.6s", MediaDetailsReader.exposureTime(0.6))
        assertEquals("0.8s", MediaDetailsReader.exposureTime(0.8))
        assertEquals("2s", MediaDetailsReader.exposureTime(2.0))
    }

    @Test
    fun dismissingTheFirstPromptIsNotADenial() {
        assertFalse(promptBlocked(explainedBefore = false, explainedNow = false, answeredInMs = 3_000))
        // First "Don't allow": Android offers the explanation, and would ask again.
        assertFalse(promptBlocked(explainedBefore = false, explainedNow = true, answeredInMs = 3_000))
        // Second one: it no longer does.
        assertTrue(promptBlocked(explainedBefore = true, explainedNow = false, answeredInMs = 3_000))
        // Denied for good earlier: answered without showing anything.
        assertTrue(promptBlocked(explainedBefore = false, explainedNow = false, answeredInMs = 40))
    }

    @Test
    fun liveItemsDropDeletedOnesAndKeepTheOrder() {
        val memory = listOf(item(3, june), item(1, june), item(2, june))
        val library = listOf(item(1, june, name = "renamed.jpg"), item(3, june))
        assertEquals(listOf(3L, 1L), liveItems(library, memory).map { it.id })
        assertEquals("renamed.jpg", liveItems(library, memory)[1].displayName)
    }

    @Test
    fun scrollLabelFollowsTheLanguagesOrder() {
        val photo = item(1, june)
        assertEquals("Jun 2024", scrollLabelFor(photo, "MMM yyyy", UTC, Locale.US))
        assertEquals("2024年6月", scrollLabelFor(photo, "yyyy年M月", UTC, Locale.JAPAN))
    }
}
