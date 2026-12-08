package dev.yuuge7.gallery.data.faces

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Similarity transform u = a·x − b·y + tx, v = b·x + a·y + ty. */
data class Similarity(val a: Float, val b: Float, val tx: Float, val ty: Float) {
    fun apply(x: Float, y: Float): Pair<Float, Float> = (a * x - b * y + tx) to (b * x + a * y + ty)
}

object FaceAlign {
    /**
     * Where the 5 landmarks land in the 112×112 crop the recognizer was trained on
     * (ArcFace template): image-left eye, image-right eye, nose, image-left mouth, image-right mouth.
     */
    val TEMPLATE_112: List<Pair<Float, Float>> = listOf(
        38.2946f to 51.6963f,
        73.5318f to 51.5014f,
        56.0252f to 71.7366f,
        41.5493f to 92.3655f,
        70.7299f to 92.2041f,
    )

    /** Least-squares similarity (rotation + uniform scale + shift) mapping [src] onto [dst]. */
    fun fit(src: List<Pair<Float, Float>>, dst: List<Pair<Float, Float>>): Similarity {
        require(src.size == dst.size && src.size >= 2)
        val n = src.size
        val mx = src.sumOf { it.first.toDouble() } / n
        val my = src.sumOf { it.second.toDouble() } / n
        val mu = dst.sumOf { it.first.toDouble() } / n
        val mv = dst.sumOf { it.second.toDouble() } / n
        var num1 = 0.0
        var num2 = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val xc = src[i].first - mx
            val yc = src[i].second - my
            val uc = dst[i].first - mu
            val vc = dst[i].second - mv
            num1 += xc * uc + yc * vc
            num2 += xc * vc - yc * uc
            den += xc * xc + yc * yc
        }
        if (den == 0.0) return Similarity(1f, 0f, (mu - mx).toFloat(), (mv - my).toFloat())
        val a = num1 / den
        val b = num2 / den
        val tx = mu - a * mx + b * my
        val ty = mv - b * mx - a * my
        return Similarity(a.toFloat(), b.toFloat(), tx.toFloat(), ty.toFloat())
    }
}

object Embeddings {
    fun normalize(v: FloatArray): FloatArray {
        var sum = 0.0
        for (x in v) sum += x * x
        val norm = sqrt(sum).toFloat()
        return if (norm == 0f) v.copyOf() else FloatArray(v.size) { v[it] / norm }
    }

    /** Cosine similarity of two L2-normalized vectors. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    fun toBytes(v: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { buf.putFloat(it) }
        return buf.array()
    }

    fun fromBytes(bytes: ByteArray): FloatArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buf.getFloat() }
    }
}

/** A person while clustering: a running mean of member embeddings. */
class Cluster(val id: Long, val named: Boolean, centroid: FloatArray, var count: Int) {
    private var sum: FloatArray = FloatArray(centroid.size) { centroid[it] * count }
    var centroid: FloatArray = Embeddings.normalize(centroid)
        private set

    fun add(e: FloatArray) {
        for (i in sum.indices) sum[i] += e[i]
        count++
        centroid = Embeddings.normalize(sum)
    }

    fun absorb(other: Cluster) {
        for (i in sum.indices) sum[i] += other.centroid[i] * other.count
        count += other.count
        centroid = Embeddings.normalize(sum)
    }
}

/**
 * Greedy online clustering: each new face joins the closest person when similar enough,
 * otherwise starts a new one. A merge pass then joins people whose averages converged.
 */
object FaceClustering {
    /** Join an existing person at or above this cosine similarity. */
    const val ASSIGN = 0.42f

    /** Merge two people whose averages are at least this similar. */
    const val MERGE = 0.50f

    fun nearest(clusters: List<Cluster>, e: FloatArray): Pair<Cluster, Float>? =
        clusters.maxByOrNull { Embeddings.cosine(it.centroid, e) }?.let { it to Embeddings.cosine(it.centroid, e) }

    /**
     * Pairs (from → into), most similar first. Candidates are found once (O(n²) dot products),
     * then re-checked against the updated averages before each merge.
     * Two named people are never merged automatically.
     */
    fun planMerges(clusters: List<Cluster>, threshold: Float = MERGE): List<Pair<Cluster, Cluster>> {
        val candidates = ArrayList<Triple<Cluster, Cluster, Float>>()
        for (i in clusters.indices) for (j in i + 1 until clusters.size) {
            val a = clusters[i]
            val b = clusters[j]
            if (a.named && b.named) continue
            val s = Embeddings.cosine(a.centroid, b.centroid)
            if (s >= threshold) candidates += Triple(a, b, s)
        }
        candidates.sortByDescending { it.third }
        val mergedInto = HashMap<Cluster, Cluster>()
        fun root(c: Cluster): Cluster {
            var x = c
            while (true) x = mergedInto[x] ?: return x
        }
        val merges = ArrayList<Pair<Cluster, Cluster>>()
        for ((p, q) in candidates) {
            val a = root(p)
            val b = root(q)
            if (a === b || (a.named && b.named)) continue
            if (Embeddings.cosine(a.centroid, b.centroid) < threshold) continue
            // Keep the named one, else the bigger one.
            val (from, into) = when {
                a.named -> b to a
                b.named -> a to b
                a.count >= b.count -> b to a
                else -> a to b
            }
            into.absorb(from)
            mergedInto[from] = into
            merges += from to into
        }
        return merges
    }
}
