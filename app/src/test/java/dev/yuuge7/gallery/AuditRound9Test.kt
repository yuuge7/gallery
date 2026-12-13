package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.GoneIds
import dev.yuuge7.gallery.data.faces.Embeddings
import dev.yuuge7.gallery.data.faces.FaceGrouping
import dev.yuuge7.gallery.data.faces.FaceQuality
import dev.yuuge7.gallery.data.faces.FaceVec
import dev.yuuge7.gallery.data.library.ImageHash
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AuditRound9Test {
    @Test
    fun aVideoSentAsAnyImageOpensAsAVideo() {
        // The provider knows the file: its concrete type wins over the sender's wildcard.
        assertEquals("video/mp4", externalMime("image/*", "video/mp4"))
        // A generic provider type loses to the sender's concrete one.
        assertEquals("image/jpeg", externalMime("image/jpeg", "application/octet-stream"))
        assertEquals("image/png", externalMime(null, "image/png"))
        assertEquals("video/*", externalMime("video/*", null))
        assertEquals("image/*", externalMime(null, null))
        assertEquals("image/*", externalMime("application/octet-stream", null))
    }

    @Test
    fun partialAccessNeverMakesHiddenPhotosLookDeleted() = runBlocking {
        // Access cut down to a few selected photos: the rest are missing from the library but not gone.
        val gone = GoneIds.find(listOf(1L, 2L, 3L), setOf(1L), { emptySet() }, { false })
        assertEquals(emptyList<Long>(), gone)
        // With full access the same picture means 2 and 3 were deleted.
        assertEquals(listOf(2L, 3L), GoneIds.find(listOf(1L, 2L, 3L), setOf(1L), { emptySet() }, { true }))
    }

    @Test
    fun topLinksKeepsTheStrongest() {
        val links = FaceGrouping.TopLinks(3)
        listOf(0.5f to 1, 0.9f to 2, 0.4f to 3, 0.7f to 4, 0.8f to 5, 0.45f to 6).forEach { (s, j) -> links.offer(s, j) }
        assertEquals(3, links.size)
        assertEquals(setOf(2, 4, 5), (0 until links.size).map { links.index[it] }.toSet())
        assertTrue(links.has(5) && !links.has(1))
    }

    @Test
    fun oneManyPhotoPersonStillGroupsWithBoundedLinks() {
        val rnd = Random(11)
        fun unit() = Embeddings.normalize(FloatArray(128) { rnd.nextFloat() - 0.5f })
        fun near(base: FloatArray): FloatArray {
            val noise = unit()
            return Embeddings.normalize(FloatArray(128) { base[it] + noise[it] * 0.6f })
        }
        // More faces of each person than links kept per face.
        val n = FaceGrouping.MAX_LINKS * 2 + 40
        val alice = unit()
        val bob = unit()
        var id = 1L
        val faces = (List(n) { FaceVec(id, 10_000 + id++, near(alice)) } + List(n) { FaceVec(id, 10_000 + id++, near(bob)) })
            .shuffled(rnd)
        val groups = FaceGrouping.groupAll(faces)
        assertEquals(2, groups.size)
        assertEquals(setOf(n), groups.map { it.count }.toSet())
    }

    @Test
    fun aFlatImageIsNeverSharperThanZeroNorUnknown() {
        val flat = IntArray(64 * 64) { 0xFF808080.toInt() }
        val face = FaceQuality.sharpness(flat, 64, 64)
        assertTrue(face >= 0f)
        // A flat crop is not clear: "unknown" (below 0) would have let it start a person.
        assertTrue(!FaceQuality.isClear(face))
        assertTrue(ImageHash.sharpness(IntArray(16 * 16) { 128 }, 16, 16) >= 0f)
    }
}
