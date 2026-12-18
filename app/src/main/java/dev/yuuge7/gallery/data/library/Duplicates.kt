package dev.yuuge7.gallery.data.library

import androidx.compose.runtime.Immutable
import dev.yuuge7.gallery.data.MediaItem
import kotlin.math.roundToInt

/** Fingerprints of small gray images (row-major luminance 0..255). Pure math, no Android. */
object ImageHash {
    /**
     * 64-bit difference hash: the image shrunk to 9×8, each bit telling whether a pixel is darker
     * than its right neighbour. Survives resizing, recompression and small color changes.
     */
    fun dHash(gray: IntArray, width: Int, height: Int): Long {
        val small = shrink(gray, width, height, 9, 8)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (small[y * 9 + x] < small[y * 9 + x + 1]) hash = hash or (1L shl bit)
            bit++
        }
        return hash
    }

    /** Area-average resample to [w]×[h]. */
    fun shrink(gray: IntArray, width: Int, height: Int, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = y * height / h
            val y1 = maxOf(y0 + 1, (y + 1) * height / h)
            for (x in 0 until w) {
                val x0 = x * width / w
                val x1 = maxOf(x0 + 1, (x + 1) * width / w)
                var sum = 0L
                for (yy in y0 until y1) for (xx in x0 until x1) sum += gray[yy * width + xx]
                out[y * w + x] = sum.toFloat() / ((y1 - y0) * (x1 - x0))
            }
        }
        return out
    }

    /** Variance of the 4-neighbour Laplacian: higher is sharper. */
    fun sharpness(gray: IntArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3) return 0f
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            val i = y * width + x
            val l = (4 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - width] - gray[i + width]).toDouble()
            sum += l
            sumSq += l * l
            n++
        }
        val mean = sum / n
        // Rounding can take a flat image's variance a hair below 0, which would read as "unknown".
        return (sumSq / n - mean * mean).toFloat().coerceAtLeast(0f)
    }

    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Side of the [tiny] image. */
    const val TINY = 16

    /** The image shrunk to [TINY]×[TINY], one unsigned byte of luminance per pixel. */
    fun tiny(gray: IntArray, width: Int, height: Int): ByteArray {
        val small = shrink(gray, width, height, TINY, TINY)
        return ByteArray(small.size) { small[it].roundToInt().coerceIn(0, 255).toByte() }
    }

    /**
     * How alike two [tiny] images are, or null when either is missing. Thresholds were measured on
     * real pairs: re-saved and resized copies differ by at most a few levels anywhere; edited
     * copies and burst shots keep a correlation above 0.95; different screenshots of the same app
     * screen, which share a coarse [dHash], fall to about 0.
     */
    fun likeness(a: ByteArray?, b: ByteArray?): Likeness? {
        if (a == null || b == null || a.size != b.size || a.isEmpty()) return null
        val n = a.size
        var sumA = 0.0
        var sumB = 0.0
        var diff = 0L
        var maxDiff = 0
        for (i in 0 until n) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            sumA += x
            sumB += y
            val d = kotlin.math.abs(x - y)
            diff += d
            if (d > maxDiff) maxDiff = d
        }
        val meanDiff = diff.toDouble() / n
        if (meanDiff <= COPY_MEAN_DIFF && maxDiff <= COPY_MAX_DIFF) return Likeness.Copy
        val meanA = sumA / n
        val meanB = sumB / n
        var cov = 0.0
        var varA = 0.0
        var varB = 0.0
        for (i in 0 until n) {
            val x = (a[i].toInt() and 0xFF) - meanA
            val y = (b[i].toInt() and 0xFF) - meanB
            cov += x * y
            varA += x * x
            varB += y * y
        }
        // Nearly flat pictures (a dark pocket shot, a blank page) have no shape to correlate.
        val flat = FLAT_STD * FLAT_STD * n
        if (varA < flat || varB < flat) return if (meanDiff <= FLAT_MEAN_DIFF) Likeness.Alike else Likeness.Different
        val correlation = cov / kotlin.math.sqrt(varA * varB)
        return if (correlation >= MIN_CORRELATION) Likeness.Alike else Likeness.Different
    }

    /** Average of [argb] pixels as 0xRRGGBB (alpha ignored). */
    fun meanColor(argb: IntArray): Int {
        if (argb.isEmpty()) return 0
        var r = 0L
        var g = 0L
        var b = 0L
        for (c in argb) {
            r += (c shr 16) and 0xFF
            g += (c shr 8) and 0xFF
            b += c and 0xFF
        }
        val n = argb.size
        return ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }

    /**
     * True when two average colors ([meanColor]) are clearly different hues: a red picture and a
     * blue one with the same layout, which the gray [tiny] images can't tell apart. Only colorful
     * averages count; a gray, dark or black-and-white photo has no hue to compare, and filters
     * (warm, cool, vivid) move the hue far less than [HUE_CLASH] degrees.
     */
    fun colorsClash(a: Int?, b: Int?): Boolean {
        if (a == null || b == null) return false
        val ha = hue(a) ?: return false
        val hb = hue(b) ?: return false
        val d = kotlin.math.abs(ha - hb).let { if (it > 180f) 360f - it else it }
        return d > HUE_CLASH
    }

    /** Hue in degrees, or null when the color is too gray or too dark to have one. */
    private fun hue(rgb: Int): Float? {
        val r = ((rgb shr 16) and 0xFF) / 255f
        val g = ((rgb shr 8) and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val chroma = max - min
        if (max < MIN_VALUE || chroma / max < MIN_SATURATION) return null
        val h = when (max) {
            r -> ((g - b) / chroma).let { if (it < 0) it + 6f else it }
            g -> (b - r) / chroma + 2f
            else -> (r - g) / chroma + 4f
        }
        return h * 60f
    }

    private const val HUE_CLASH = 45f
    private const val MIN_SATURATION = 0.25f
    private const val MIN_VALUE = 0.15f
    private const val COPY_MEAN_DIFF = 2.0
    private const val COPY_MAX_DIFF = 6
    private const val MIN_CORRELATION = 0.9
    private const val FLAT_STD = 4.0
    private const val FLAT_MEAN_DIFF = 6.0
}

enum class Likeness { Copy, Alike, Different }

/** Photos that look the same, best one first. */
@Immutable
data class DuplicateGroup(
    val items: List<MediaItem>,
    /** True when every photo is a near-exact copy; false for similar shots taken moments apart. */
    val exact: Boolean,
) {
    val key: String get() = items.map { it.id }.sorted().joinToString(",")
    val best: MediaItem get() = items.first()
    /** Bytes freed by keeping only [best]. */
    val savings: Long get() = items.drop(1).sumOf { it.size }
}

object DuplicateFinder {
    /**
     * Hashes this close may be the same picture (a copy, a resized, re-saved or edited version);
     * [ImageHash.likeness] confirms it.
     */
    const val EXACT_DISTANCE = 4

    /** Hashes this close, taken within [BURST_MS] of each other, are shots of the same moment. */
    const val SIMILAR_DISTANCE = 10
    const val BURST_MS = 60_000L

    /** Band buckets bigger than this compare each photo only with its [BIG_BUCKET_WINDOW] hash neighbours. */
    private const val MAX_BUCKET = 2_000
    private const val BIG_BUCKET_WINDOW = 64

    /**
     * Similar shots: each photo is compared with at most this many next ones in time. Thousands taken
     * in one minute (scans, a timelapse) would otherwise cost n² checks; a burst still forms one group,
     * since neighbours link through each other.
     */
    private const val BURST_WINDOW = 64

    /**
     * Groups photos that look alike. Nothing is decided here: the caller shows the groups and the
     * user chooses what, if anything, goes to the trash. [notDuplicates] are pairs the user said
     * are different photos; they never end up in the same group because of each other.
     */
    fun find(
        items: List<MediaItem>,
        info: Map<Long, MediaInfoEntity>,
        notDuplicates: Set<Pair<Long, Long>> = emptySet(),
    ): List<DuplicateGroup> {
        val photos = items.filter { !it.isVideo && (info[it.id]?.dhash ?: 0L) != 0L && info[it.id]?.dateModified == it.dateModified }
        if (photos.size < 2) return emptyList()
        val hash = LongArray(photos.size) { info.getValue(photos[it].id).dhash }
        val tiny = Array(photos.size) { info.getValue(photos[it].id).tiny }
        val color = Array(photos.size) { info.getValue(photos[it].id).color }
        // The gray tiny images decide, unless the two pictures are plainly different colors.
        fun likeness(i: Int, j: Int): Likeness? =
            if (ImageHash.colorsClash(color[i], color[j])) Likeness.Different else ImageHash.likeness(tiny[i], tiny[j])
        val parent = IntArray(photos.size) { it }
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var j = i
            while (parent[j] != r) { val next = parent[j]; parent[j] = r; j = next }
            return r
        }
        val exactPairs = HashSet<Long>()
        // "Not duplicates" holds for whole groups, not only the direct pair: when C is a copy of
        // both A and B, linking A–C and B–C must not pull A and B back together. Each group keeps
        // its members and every photo one of them was said to differ from.
        val partners = HashMap<Long, MutableSet<Long>>()
        for ((a, b) in notDuplicates) {
            partners.getOrPut(a) { HashSet() } += b
            partners.getOrPut(b) { HashSet() } += a
        }
        val members = HashMap<Int, MutableList<Long>>()
        val blocked = HashMap<Int, MutableSet<Long>>()
        fun link(i: Int, j: Int, exact: Boolean) {
            val ri = root(i)
            val rj = root(j)
            if (ri == rj) {
                if (exact) exactPairs += pairKey(i, j)
                return
            }
            if (partners.isNotEmpty()) {
                val mi = members.getOrPut(ri) { mutableListOf(photos[ri].id) }
                val mj = members.getOrPut(rj) { mutableListOf(photos[rj].id) }
                val bi = blocked.getOrPut(ri) { partners[photos[ri].id]?.toHashSet() ?: HashSet() }
                val bj = blocked.getOrPut(rj) { partners[photos[rj].id]?.toHashSet() ?: HashSet() }
                // The relation is symmetric: one direction finds every clash.
                val (small, big) = if (mi.size <= mj.size) mi to bj else mj to bi
                if (small.any { it in big }) return
                mj += mi
                bj += bi
                members.remove(ri)
                blocked.remove(ri)
            }
            parent[ri] = rj
            if (exact) exactPairs += pairKey(i, j)
        }

        // Near-exact copies: within distance 4, so at least one of five 13-bit bands is equal
        // (pigeonhole). Compare only photos that share a band.
        val bands = 5
        for (band in 0 until bands) {
            val buckets = HashMap<Long, MutableList<Int>>()
            for (i in photos.indices) buckets.getOrPut((hash[i] ushr (band * 13)) and 0x1FFF) { ArrayList() } += i
            for (bucket in buckets.values) {
                if (bucket.size < 2) continue
                // A huge bucket (many flat or same-layout frames share a band) would cost n² checks:
                // there only photos next to each other in full-hash order are compared, which still
                // finds copies (near-equal hashes sort together) instead of skipping the bucket.
                val big = bucket.size > MAX_BUCKET
                if (big) bucket.sortBy { hash[it] }
                for (x in bucket.indices) for (y in x + 1 until (if (big) minOf(bucket.size, x + 1 + BIG_BUCKET_WINDOW) else bucket.size)) {
                    val i = bucket[x]
                    val j = bucket[y]
                    if (ImageHash.distance(hash[i], hash[j]) > EXACT_DISTANCE) continue
                    // The coarse hash only finds candidates; the tiny image decides. Without one
                    // (an older row) the hash alone counts.
                    when (likeness(i, j)) {
                        Likeness.Copy, null -> link(i, j, exact = true)
                        Likeness.Alike -> link(i, j, exact = false)
                        Likeness.Different -> Unit
                    }
                }
            }
        }
        // Similar shots: neighbours in time (the list is sorted newest first, as the library is).
        val byTime = photos.indices.sortedBy { photos[it].dateTaken }
        for (x in byTime.indices) {
            var y = x + 1
            while (y < byTime.size && y - x <= BURST_WINDOW && photos[byTime[y]].dateTaken - photos[byTime[x]].dateTaken <= BURST_MS) {
                val i = byTime[x]
                val j = byTime[y]
                if (ImageHash.distance(hash[i], hash[j]) <= SIMILAR_DISTANCE &&
                    likeness(i, j) != Likeness.Different
                ) link(i, j, exact = false)
                y++
            }
        }

        val groups = photos.indices.groupBy { root(it) }.values.filter { it.size >= 2 }
        return groups.map { members ->
            val list = members.map { photos[it] }
            // Exact when every photo is a near-copy of another one in the group.
            val exact = members.all { m -> members.any { o -> o != m && pairKey(m, o) in exactPairs } }
            DuplicateGroup(rank(list, info), exact)
        }.sortedByDescending { it.items.maxOf { item -> item.dateTaken } }
    }

    /**
     * Best first: a favorite, then the most pixels, then the sharpest, then the biggest file,
     * then the oldest (usually the original rather than a copy).
     */
    fun rank(items: List<MediaItem>, info: Map<Long, MediaInfoEntity>): List<MediaItem> =
        items.sortedWith(
            compareByDescending<MediaItem> { it.isFavorite }
                .thenByDescending { it.width.toLong() * it.height }
                .thenByDescending { sharpnessBucket(info[it.id]?.sharpness ?: -1f) }
                .thenByDescending { it.size }
                .thenBy { it.dateAdded }
                .thenBy { it.id }
        )

    /** Sharpness differences under ~15% are noise from recompression; treat them as equal. */
    private fun sharpnessBucket(v: Float): Int = if (v <= 0f) 0 else (kotlin.math.ln(v.toDouble()) / 0.15).toInt()

    private fun pairKey(i: Int, j: Int): Long = minOf(i, j).toLong() shl 32 or maxOf(i, j).toLong()
}
