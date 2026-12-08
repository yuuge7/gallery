package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.faces.Cluster
import dev.yuuge7.gallery.data.faces.Embeddings
import dev.yuuge7.gallery.data.faces.FaceAlign
import dev.yuuge7.gallery.data.faces.FaceClustering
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

    @Test
    fun twoPeopleStaySeparateAndNoisyCopiesJoin() {
        val rnd = Random(7)
        fun unit() = Embeddings.normalize(FloatArray(128) { rnd.nextFloat() - 0.5f })
        fun near(base: FloatArray) = Embeddings.normalize(FloatArray(128) { base[it] + (rnd.nextFloat() - 0.5f) * 0.04f })

        val alice = unit()
        val bob = unit()
        val clusters = mutableListOf<Cluster>()
        var nextId = 1L
        val faces = List(10) { near(alice) } + List(10) { near(bob) }
        val assignment = faces.map { e ->
            val hit = FaceClustering.nearest(clusters, e)
            if (hit != null && hit.second >= FaceClustering.ASSIGN) {
                hit.first.add(e)
                hit.first.id
            } else {
                Cluster(nextId++, false, e, 1).also { clusters += it }.id
            }
        }
        assertEquals(2, clusters.size)
        assertEquals(1, assignment.take(10).distinct().size)
        assertEquals(1, assignment.drop(10).distinct().size)
        assertTrue(FaceClustering.planMerges(clusters).isEmpty())
    }

    @Test
    fun mergeKeepsNamedPersonAndNeverJoinsTwoNamed() {
        val e = Embeddings.normalize(FloatArray(128) { 1f })
        val named = Cluster(1, true, e, 2)
        val unnamed = Cluster(2, false, e, 5)
        val otherNamed = Cluster(3, true, e, 1)
        val merges = FaceClustering.planMerges(listOf(named, unnamed, otherNamed))
        assertEquals(1, merges.size)
        assertEquals(2L, merges[0].first.id)
        assertTrue(merges[0].second.named)
    }
}
