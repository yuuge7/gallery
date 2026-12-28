package dev.yuuge7.gallery

import dev.yuuge7.gallery.ui.AppState
import dev.yuuge7.gallery.ui.SavedCopy
import dev.yuuge7.gallery.ui.withCopies
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SavedCopyTest {
    private val day = LocalDateTime.of(2023, 6, 12, 10, 0)
    private val a = item(1, day.plusHours(3), favorite = true)
    private val b = item(2, day.plusHours(2), favorite = true)
    private val other = item(3, day.plusHours(1))
    private val copy = item(9, day.plusHours(2), name = "IMG_2_edited.jpg")
    private val library = listOf(a, copy, b, other)

    @Test
    fun aCopyShowsNextToItsOriginalInAListItIsNotPartOf() {
        // Favorites holds a and b; the copy of b is no favorite.
        assertEquals(listOf(a, copy, b), withCopies(listOf(a, b), library, listOf(SavedCopy(copy.id, b.id))))
    }

    @Test
    fun aListThatAlreadyHasTheCopyStaysAsItIs() {
        assertEquals(library, withCopies(library, library, listOf(SavedCopy(copy.id, b.id))))
        assertSame(library, withCopies(library, library, emptyList()))
    }

    @Test
    fun aCopyNotReadYetOrDeletedIsLeftOut() {
        val copies = listOf(SavedCopy(copy.id, b.id))
        assertEquals(listOf(a, b), withCopies(listOf(a, b), null, copies))
        assertEquals(listOf(a, b), withCopies(listOf(a, b), listOf(a, b, other), copies))
    }

    @Test
    fun aCopyOfACopyAndACopyWhoseOriginalIsGone() {
        val second = item(10, day.plusHours(2), name = "IMG_2_edited_2.jpg")
        val copies = listOf(SavedCopy(copy.id, b.id), SavedCopy(second.id, copy.id))
        assertEquals(listOf(a, second, copy, b), withCopies(listOf(a, b), listOf(a, second, copy, b), copies))
        // b was deleted afterwards: its copy stays open.
        assertEquals(listOf(a, copy), withCopies(listOf(a), listOf(a, copy), listOf(SavedCopy(copy.id, b.id))))
    }

    @Test
    fun onlyTheOpenViewerFollowsASavedCopy() {
        val state = AppState()
        state.copySaved(copy.id, b.id)
        assertNull(state.viewerJumpTo)

        state.openViewer(flowOf(listOf(a, b)), listOf(a, b), b)
        state.copySaved(copy.id, b.id)
        assertEquals(copy.id, state.viewerJumpTo)
        assertEquals(listOf(SavedCopy(copy.id, b.id)), state.viewerCopies)

        state.closeViewer()
        assertNull(state.viewerJumpTo)
        assertTrue(state.viewerCopies.isEmpty())
    }
}
