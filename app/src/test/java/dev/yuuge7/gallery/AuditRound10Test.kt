package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.ArchiveNames
import dev.yuuge7.gallery.data.Attempts
import dev.yuuge7.gallery.data.library.DuplicateFinder
import dev.yuuge7.gallery.data.library.MediaInfoEntity
import dev.yuuge7.gallery.data.retrying
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.liveItems
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.Random

class AuditRound10Test {
    @Test
    fun aFailingPhotoIsRetriedBeforeItIsGivenUpOn() {
        val attempts = Attempts(max = 3)
        assertFalse(attempts.failed(1, 100))
        assertFalse(attempts.failed(1, 100))
        // Another photo, or another version of the same one, keeps its own count.
        assertFalse(attempts.failed(2, 100))
        assertFalse(attempts.failed(1, 200))
        assertTrue(attempts.failed(1, 100))
    }

    @Test
    fun zipEntryNamesCantLeaveTheTargetFolder() {
        assertEquals(
            listOf("file", "file (2)", "C_x.jpg", "a_b.jpg", "file (3)"),
            ArchiveNames.unique(listOf("..", ".", "C:x.jpg", "a\u0000b.jpg", " ")),
        )
    }

    @Test
    fun aTrailingDotIsNotKeptInNames() {
        assertEquals("photo", MediaActions.cleanFileName("photo."))
        assertEquals("photo", MediaActions.cleanFileName("photo . "))
        assertEquals("v1.2", MediaActions.cleanFileName("v1.2"))
        assertEquals("Use letters or numbers", MediaActions.nameError("..."))
    }

    @Test
    fun aCopyInAnOverfullHashBucketIsStillFound() {
        // 2,500 unrelated photos share band 0 of their hash (flat or same-layout frames do), so its
        // bucket is over the size where every pair is compared. The copy pair shares only that band.
        val random = Random(1)
        val band0 = 0x0ABCL
        val t = LocalDateTime.of(2020, 1, 1, 12, 0)
        val base = (0x1234_5678_9ABCL shl 13) or band0
        val copy = base xor (1L shl 13) xor (1L shl 26) xor (1L shl 39) xor (1L shl 52) // distance 4
        val hashes = listOf(base, copy) + List(2_500) { (random.nextLong() and 0x1FFFL.inv()) or band0 }
        val items = hashes.indices.map { i -> item(i + 1L, t.plusDays(i.toLong())) }
        val infos = items.associate { item ->
            item.id to MediaInfoEntity(item.id, item.dateModified, hashes[(item.id - 1).toInt()], 10f, null, null, null, null, null, false, null)
        }
        val groups = DuplicateFinder.find(items, infos)
        assertTrue(groups.any { g -> g.items.map { it.id }.toSet() == setOf(1L, 2L) })
    }

    @Test
    fun aViewerOnAFixedListFollowsTheLibrary() = runBlocking {
        val t = LocalDateTime.of(2026, 1, 1, 12, 0)
        val a = item(1, t)
        val b = item(2, t)
        val c = item(3, t)
        val media = MutableStateFlow<List<dev.yuuge7.gallery.data.MediaItem>?>(null)
        assertNull(liveItems(media, listOf(a, b)).first())
        // b was trashed, a favorited; c (not in the group) is ignored.
        media.value = listOf(c, a.copy(isFavorite = true))
        assertEquals(listOf(a.copy(isFavorite = true)), liveItems(media, listOf(a, b)).first())
    }

    @Test
    fun aFailedDatabaseFlowStartsAgain() = runBlocking {
        var runs = 0
        val values = flow {
            runs++
            if (runs == 1) error("database is locked")
            emit(runs)
        }.retrying().toList()
        assertEquals(listOf(2), values)
    }
}
