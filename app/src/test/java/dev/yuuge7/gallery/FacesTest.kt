package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.ArchiveNames
import dev.yuuge7.gallery.data.faces.Embeddings
import dev.yuuge7.gallery.data.faces.FaceAlign
import dev.yuuge7.gallery.data.faces.FaceGrouping
import dev.yuuge7.gallery.data.faces.FaceQuality
import dev.yuuge7.gallery.data.faces.FaceVec
import dev.yuuge7.gallery.data.faces.Group
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class FacesTest {
    @Test
    fun alignRecoversKnownSimilarity() {
        // Template points rotated 20°, scaled 3x and shifted: fitting must undo exactly that.
        val angle = Math.toRadians(20.0)
        val s = 3.0
        val src = FaceAlign.TEMPLATE_112.map { (x, y) ->
            ((s * (cos(angle) * x - sin(angle) * y)) + 400).toFloat() to ((s * (sin(angle) * x + cos(angle) * y)) + 250).toFloat()
        }
        val t = FaceAlign.fit(src, FaceAlign.TEMPLATE_112)
        src.zip(FaceAlign.TEMPLATE_112).forEach { (p, q) ->
            val (u, v) = t.apply(p.first, p.second)
            assertEquals(q.first, u, 1e-2f)
            assertEquals(q.second, v, 1e-2f)
        }
    }

    @Test
    fun embeddingBytesRoundTrip() {
        val v = FloatArray(128) { it * 0.25f - 3f }
        assertArrayEquals(v, Embeddings.fromBytes(Embeddings.toBytes(v)), 0f)
    }

    private val rnd = Random(7)
    private fun unit() = Embeddings.normalize(FloatArray(128) { rnd.nextFloat() - 0.5f })

    /** A face of [base] with noise; [spread] 0.6 gives about 0.75 similarity to the base. */
    private fun near(base: FloatArray, spread: Float = 0.6f): FloatArray {
        val noise = Embeddings.normalize(FloatArray(128) { rnd.nextFloat() - 0.5f })
        return Embeddings.normalize(FloatArray(128) { base[it] + noise[it] * spread })
    }

    /** Somebody who looks like [base]: about [similarity] cosine to them. */
    private fun lookAlike(base: FloatArray, similarity: Float): FloatArray {
        val other = unit()
        val dot = Embeddings.cosine(base, other)
        val ortho = Embeddings.normalize(FloatArray(128) { other[it] - dot * base[it] })
        val s = similarity
        val c = kotlin.math.sqrt(1 - s * s)
        return Embeddings.normalize(FloatArray(128) { s * base[it] + c * ortho[it] })
    }

    private var nextFace = 1L
    private fun face(e: FloatArray, mediaId: Long = nextFace + 1000) = FaceVec(nextFace++, mediaId, e)

    @Test
    fun twoPeopleStaySeparateAndNoisyCopiesJoin() {
        val alice = unit()
        val bob = unit()
        val faces = List(10) { face(near(alice)) } + List(10) { face(near(bob)) }
        val groups = FaceGrouping.groupAll(faces)
        assertEquals(2, groups.size)
        assertEquals(setOf(10), groups.map { it.count }.toSet())
    }

    @Test
    fun lookAlikesStayApart() {
        // Mother and daughter: their typical faces are 0.45 similar, closer than strangers.
        val mother = unit()
        val daughter = lookAlike(mother, 0.45f)
        val faces = List(30) { face(near(mother)) } + List(30) { face(near(daughter)) }
        val groups = FaceGrouping.groupAll(faces.shuffled(rnd))
        assertEquals(2, groups.size)
        groups.forEach { g ->
            val ids = g.members.map { it.id }
            assertTrue(ids.all { it <= 30 } || ids.all { it > 30 })
        }
    }

    /** Two pieces of faces around centres [similarity] apart, [size] faces each. */
    private fun twoPieces(size: Int, similarity: Float): Pair<List<FaceVec>, List<FaceVec>> {
        val c1 = unit()
        val c2 = lookAlike(c1, similarity)
        return List(size) { face(near(c1, 0.3f)) } to List(size) { face(near(c2, 0.3f)) }
    }

    private fun link(a: List<FaceVec>, b: List<FaceVec>): Float {
        val ga = Group(-1, false).apply { a.forEach(::add) }
        val gb = Group(-2, false).apply { b.forEach(::add) }
        return FaceGrouping.meanLink(ga, gb)
    }

    @Test
    fun mergeBarComesDownForBigGroups() {
        val p = FaceGrouping.Params()
        assertEquals(FaceGrouping.MERGE, p.mergeFor(1, 1), 1e-6f)
        assertEquals(FaceGrouping.MERGE, p.mergeFor(6, 300), 1e-6f)
        assertEquals((FaceGrouping.MERGE + FaceGrouping.MERGE_LARGE) / 2, p.mergeFor(12, 12), 1e-6f)
        assertTrue(p.mergeFor(100, 300) < FaceGrouping.MERGE_LARGE + 0.01f)
    }

    @Test
    fun bigPiecesOfOnePersonJoin() {
        // One person in two settings (say, glasses and sunglasses filters): 30 photos each,
        // on average a bit under the small-group bar to each other.
        val (a, b) = twoPieces(30, 0.39f)
        val cross = link(a, b)
        val p = FaceGrouping.Params()
        assertTrue("cross $cross", cross > p.mergeFor(30, 30) && cross < FaceGrouping.MERGE)
        val groups = FaceGrouping.groupAll((a + b).shuffled(rnd))
        assertEquals(1, groups.size)
    }

    @Test
    fun smallLookAlikeGroupsStayApart() {
        // Same closeness, but only 4 photos each: too little to trust, so they stay apart.
        val (a, b) = twoPieces(4, 0.39f)
        val cross = link(a, b)
        assertTrue("cross $cross", cross > FaceGrouping.Params().mergeFor(30, 30) && cross < FaceGrouping.MERGE)
        val groups = FaceGrouping.groupAll((a + b).shuffled(rnd))
        assertEquals(2, groups.size)
    }

    @Test
    fun collageOfOneFaceIsOnePerson() {
        // Two copies of a collage repeat one face 8 times each; it must not split the person.
        val alice = unit()
        val photos = List(20) { face(near(alice)) }
        val collages = listOf(1L, 2L).flatMap { m ->
            val tile = near(alice, 0.3f)
            List(8) { face(near(tile, 0.1f), mediaId = m) }
        }
        val groups = FaceGrouping.groupAll((photos + collages).shuffled(rnd))
        assertEquals(1, groups.size)
        assertEquals(22, groups[0].media.size)
    }

    @Test
    fun facesInOnePhotoAreNeverOnePerson() {
        // Twins-like faces in the same photo must not share a person, even if very similar.
        val a = unit()
        val b = lookAlike(a, 0.8f)
        val photos = (1L..5L).flatMap { m -> listOf(face(near(a, 0.3f), m), face(near(b, 0.3f), m)) }
        val groups = FaceGrouping.groupAll(photos)
        groups.forEach { g -> assertEquals(g.count, g.media.size) }
        assertTrue(groups.size >= 2)
    }

    @Test
    fun rejectedFaceGoesElsewhere() {
        val alice = unit()
        val groups = mutableListOf(Group(1, true).apply { repeat(5) { add(face(near(alice))) } })
        val f = face(near(alice))
        var next = -1L
        FaceGrouping.assign(groups, listOf(f), mapOf(f.id to setOf(1L))) { next-- }
        assertEquals(5, groups[0].count)
        assertEquals(2, groups.size)
    }

    @Test
    fun mergeKeepsNamedPersonAndNeverJoinsTwoNamed() {
        val e = unit()
        val named = Group(1, true).apply { repeat(2) { add(face(near(e, 0.2f))) } }
        val unnamed = Group(2, false).apply { repeat(5) { add(face(near(e, 0.2f))) } }
        val otherNamed = Group(3, true).apply { add(face(near(e, 0.2f))) }
        val merges = FaceGrouping.planMerges(listOf(named, unnamed, otherNamed))
        assertEquals(1, merges.size)
        assertEquals(2L, merges[0].first.id)
        assertTrue(merges[0].second.named)
    }

    @Test
    fun regroupHandsNamesToLargestOverlap() {
        val a = Group(-1, false).apply { (1L..6L).forEach { add(FaceVec(it, it, unit())) } }
        val b = Group(-2, false).apply { (7L..9L).forEach { add(FaceVec(it, it, unit())) } }
        // Old person 50 held everything; person 60 held one of b's faces.
        val old = (1L..9L).associateWith { 50L } + (9L to 60L)
        val heirs = FaceGrouping.inherit(listOf(a, b), old)
        assertEquals(50L, heirs[0])
        assertEquals(60L, heirs[1])
        // Faces the user took off person 50 make b a worse heir for it.
        val rejected = (7L..9L).associateWith { setOf(50L) }
        val heirs2 = FaceGrouping.inherit(listOf(b, a), old, rejected)
        assertEquals(50L, heirs2[1])
    }

    @Test
    fun sharpnessSeesDetail() {
        val flat = IntArray(112 * 112) { 0xFF808080.toInt() }
        val checker = IntArray(112 * 112) { i -> if ((i % 112 + i / 112) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        assertEquals(0f, FaceQuality.sharpness(flat, 112, 112), 1e-3f)
        assertTrue(FaceQuality.sharpness(checker, 112, 112) > FaceQuality.MIN_SHARPNESS)
        assertTrue(FaceQuality.isClear(-1f))
    }

    @Test
    fun blurryFacesNeverStartOrGlueAPerson() {
        val alice = unit()
        val bob = lookAlike(alice, 0.3f)
        val clearA = List(6) { face(near(alice, 0.3f)) }
        val clearB = List(6) { face(near(bob, 0.3f)) }
        // Half-way faces (blurry: close to both on average) must not pull Alice and Bob together.
        val mid = Embeddings.normalize(FloatArray(128) { alice[it] + bob[it] })
        val blurry = List(6) { FaceVec(nextFace++, nextFace + 5000, near(mid, 0.3f), clear = false) }
        val groups = FaceGrouping.groupAll(clearA + clearB + blurry)
        assertEquals(2, groups.size)
        val a = clearA.map { it.id }.toSet()
        val b = clearB.map { it.id }.toSet()
        groups.forEach { g -> assertTrue(g.members.none { it.id in a } || g.members.none { it.id in b }) }
    }

    @Test
    fun oneLookAlikePhotoDoesNotPullSomeoneIn() {
        // Bob resembles one of Alice's photos closely, but not Alice as a whole.
        val alice = unit()
        val photos = List(8) { face(near(alice, 0.5f)) }
        val bobFace = Embeddings.normalize(FloatArray(128) { photos[0].embedding[it] + unit()[it] * 1.2f })
        val groups = mutableListOf(Group(1, true).apply { photos.forEach(::add) })
        val top = photos.maxOf { Embeddings.cosine(it.embedding, bobFace) }
        val mean = groups[0].meanSimilarity(bobFace)
        assertTrue("setup: close to one photo ($top), far on average ($mean)", top > mean + 0.1f)
        var next = -1L
        if (mean < FaceGrouping.ASSIGN) {
            FaceGrouping.assign(groups, listOf(face(bobFace))) { next-- }
            assertEquals(8, groups[0].count)
        }
    }

    @Test
    fun regroupNeverMixesTwoNamedPeople() {
        // Same face, but the user named the two groups differently: keep them apart.
        val e = unit()
        val anna = List(4) { FaceVec(nextFace++, nextFace + 7000, near(e, 0.2f), owner = 100) }
        val bea = List(4) { FaceVec(nextFace++, nextFace + 7000, near(e, 0.2f), owner = 200) }
        val groups = FaceGrouping.groupAll(anna + bea)
        groups.forEach { g -> assertTrue(g.owners.size <= 1) }
        assertEquals(2, groups.size)
    }

    @Test
    fun namedPersonInheritsBeforeUnnamedDuplicate() {
        // "Anna" (named, 3 faces) and unnamed duplicate 60 (5 faces) regroup into one group.
        val g = Group(-1, false).apply { (1L..8L).forEach { add(FaceVec(it, it, unit())) } }
        val old = (1L..3L).associateWith { 50L } + (4L..8L).associateWith { 60L }
        assertEquals(60L, FaceGrouping.inherit(listOf(g), old)[0])
        assertEquals(50L, FaceGrouping.inherit(listOf(g), old, preferred = setOf(50L))[0])
    }

    @Test
    fun mergeKeepsExistingPersonOverNewGroup() {
        val e = unit()
        val existing = Group(7, false).apply { repeat(2) { add(face(near(e, 0.2f))) } }
        val fresh = Group(-3, false).apply { repeat(5) { add(face(near(e, 0.2f))) } }
        val merges = FaceGrouping.planMerges(listOf(existing, fresh))
        assertEquals(1, merges.size)
        assertEquals(7L, merges[0].second.id)
    }

    @Test
    fun archiveNamesAreUniqueIgnoringCase() {
        assertEquals(
            listOf("IMG_1.jpg", "img_1 (2).jpg", "IMG_1 (3).jpg", "a_b.png", "noext", "noext (2)"),
            ArchiveNames.unique(listOf("IMG_1.jpg", "img_1.jpg", "IMG_1.jpg", "a/b.png", "noext", "noext")),
        )
    }
}
