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

/**
 * One detected face as grouping sees it. A face that is not [clear] (blurry, tiny, smeared)
 * has an unreliable embedding: it may join someone it is very close to, but it never starts a
 * person and never links two people.
 */
class FaceVec(
    val id: Long,
    val mediaId: Long,
    val embedding: FloatArray,
    val clear: Boolean = true,
    /** When regrouping: the named person this face belonged to (0 if none). Two names never mix. */
    val owner: Long = 0,
    /** The whole face is in the photo; only such faces make a good cover. */
    val framed: Boolean = true,
)

object FaceQuality {
    /**
     * Below this [sharpness] a face is too blurry to group on its own. Sharpness is the variance
     * of the Laplacian over the 112×112 aligned grey face (0..255 levels).
     */
    const val MIN_SHARPNESS = 45f

    fun isClear(sharpness: Float): Boolean = sharpness < 0f || sharpness >= MIN_SHARPNESS

    /** Variance of the 4-neighbour Laplacian of an ARGB image; higher is sharper. */
    fun sharpness(pixels: IntArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3) return 0f
        val grey = FloatArray(pixels.size) { i ->
            val p = pixels[i]
            0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
        }
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            val i = y * width + x
            val l = grey[i - 1] + grey[i + 1] + grey[i - width] + grey[i + width] - 4 * grey[i]
            sum += l
            sumSq += l * l
            n++
        }
        val mean = sum / n
        // Rounding can take a flat image's variance a hair below 0, which would read as "unknown".
        return (sumSq / n - mean * mean).toFloat().coerceAtLeast(0f)
    }
}

/**
 * A person while grouping: member faces plus the sum of their embeddings. With the sum, the
 * average similarity between a face (or another group) and every member is one dot product.
 * [id] is the person row id, or a negative placeholder until the group is written.
 */
class Group(var id: Long, val named: Boolean, dim: Int = 128) {
    val members = ArrayList<FaceVec>()
    val sum = FloatArray(dim)

    /** This person's faces in each photo: usually one, more when the photo repeats a face. */
    private val byMedia = HashMap<Long, MutableList<FaceVec>>()
    val media: Set<Long> get() = byMedia.keys

    /** Named people (see [FaceVec.owner]) whose faces are in this group. */
    val owners = HashSet<Long>()

    val count: Int get() = members.size

    /** Joining would put two differently named people's faces together. */
    fun clashes(other: Group): Boolean =
        owners.isNotEmpty() && other.owners.isNotEmpty() && (owners.size > 1 || other.owners.size > 1 || owners != other.owners)

    fun clashes(face: FaceVec): Boolean = face.owner != 0L && owners.isNotEmpty() && face.owner !in owners

    val centroid: FloatArray get() = Embeddings.normalize(sum)

    /**
     * [face] can't be this person: this person is already someone else in the same photo.
     * A face nearly identical to theirs there is the same person repeated (a collage, a sticker
     * sheet, a video call showing the same face twice), not a second person.
     */
    fun conflicts(face: FaceVec): Boolean =
        byMedia[face.mediaId]?.any { !FaceGrouping.isRepeat(it, face) } == true

    /** Some photo has a face of each group that are two different people. */
    fun conflicts(other: Group): Boolean {
        val (small, big) = if (byMedia.size <= other.byMedia.size) this to other else other to this
        for ((mediaId, faces) in small.byMedia) {
            val there = big.byMedia[mediaId] ?: continue
            if (faces.any { f -> there.any { !FaceGrouping.isRepeat(it, f) } }) return true
        }
        return false
    }

    fun clear() {
        members.clear()
        byMedia.clear()
        owners.clear()
        sum.fill(0f)
    }

    fun add(face: FaceVec) {
        members += face
        byMedia.getOrPut(face.mediaId) { ArrayList(1) } += face
        if (face.owner != 0L) owners += face.owner
        for (i in sum.indices) sum[i] += face.embedding[i]
    }

    fun absorb(other: Group) {
        other.members.forEach(::add)
    }

    /**
     * The face that shows this person best: the most typical one (closest to all the others),
     * preferring clear faces that are whole in the photo. The biggest face is usually a cropped
     * close-up or a video call.
     */
    fun cover(): FaceVec? {
        val pool = members.filter { it.clear && it.framed }.ifEmpty { members.filter { it.clear } }.ifEmpty { members }
        return pool.maxByOrNull { Embeddings.cosine(it.embedding, sum) }
    }

    /** Average cosine similarity between [e] and every member. */
    fun meanSimilarity(e: FloatArray): Float =
        if (count == 0) 0f else Embeddings.cosine(e, sum) / count
}

/**
 * Face grouping, built to keep look-alikes (a mother and her daughter, two lads with the same
 * haircut) apart. Measured on a real library, a wrong face usually sits close to *a few* of a
 * person's photos but far from the person as a whole; a right one is close to most of them.
 * So every decision uses the average similarity to *all* of a person's faces (average linkage):
 *  - from scratch: start with one group per face and keep merging the closest pair while their
 *    faces are on average similar enough (see [Params.mergeFor]);
 *  - new photos: a face joins the person it is on average closest to, if at least [ASSIGN];
 *    then new or grown people are merged on the same test;
 *  - faces in the same photo are never the same person, unless nearly identical ([REPEAT]: a
 *    collage repeating one face); two named people are never merged; a
 *    face never goes back to a person the user said it isn't.
 * Blurry, tiny or odd faces are far from everyone on average, so they stay on their own (People
 * only lists someone seen in at least [People.MIN_PHOTOS] photos) instead of gluing different people together.
 */
object FaceGrouping {
    /*
     * Thresholds are for AdaFace embeddings ([FaceEmbedder]), measured on 5,324 labeled faces
     * (158 people with 10+ photos, 1,000 strangers): two different people average 0.01; one
     * stranger pair in 100,000 reaches 0.40; 95% of same-person pairs are above 0.46. Replaying
     * this grouping there: at 0.35 it puts 99.8% of a person's photo pairs together with one
     * wrong pair in 5,000; 0.38 keeps a margin for family photos (children, relatives, blur).
     */

    /** Joining a person: average similarity to all of their faces. */
    const val ASSIGN = 0.38f

    /** Merging two small people: average similarity between all their faces. */
    const val MERGE = 0.38f

    /**
     * Merging two people who both have many faces. Their average comes from many pairs, so it is
     * steady; and a person seen in many settings (glasses, sunglasses filters, masks, years
     * apart) averages lower against themselves.
     */
    const val MERGE_LARGE = 0.32f

    /** Up to this many faces in the smaller group the bar is [MERGE]; at twice as many, halfway down. */
    private const val MERGE_SIZE = 6f

    /** A face that isn't clear joins someone only when this close; otherwise it stays ungrouped. */
    const val ASSIGN_UNCLEAR = 0.50f

    /**
     * Two faces in one photo this similar are the same face repeated, not two people: a collage
     * or a sticker sheet repeating one face. Copies score above 0.9; different people stay far
     * below (one pair of strangers in 100,000 reaches 0.40).
     */
    const val REPEAT = 0.85f

    /** Most grouping candidates kept per face when grouping from scratch (see [groupAll]). */
    internal const val MAX_LINKS = 128

    /** The [capacity] highest-scoring links offered, as a min-heap on score (lowest at 0). */
    internal class TopLinks(private val capacity: Int) {
        var score = FloatArray(minOf(8, capacity))
        var index = IntArray(score.size)
        var size = 0
            private set

        fun offer(s: Float, j: Int) {
            if (size < capacity) {
                if (size == score.size) {
                    val grown = minOf(capacity, size * 2)
                    score = score.copyOf(grown)
                    index = index.copyOf(grown)
                }
                score[size] = s
                index[size] = j
                var c = size++
                while (c > 0) {
                    val p = (c - 1) / 2
                    if (score[p] <= score[c]) break
                    swap(p, c)
                    c = p
                }
            } else if (s > score[0]) {
                score[0] = s
                index[0] = j
                var p = 0
                while (true) {
                    val l = 2 * p + 1
                    if (l >= size) break
                    val c = if (l + 1 < size && score[l + 1] < score[l]) l + 1 else l
                    if (score[p] <= score[c]) break
                    swap(p, c)
                    p = c
                }
            }
        }

        fun has(j: Int): Boolean {
            for (k in 0 until size) if (index[k] == j) return true
            return false
        }

        private fun swap(a: Int, b: Int) {
            val s = score[a]; score[a] = score[b]; score[b] = s
            val i = index[a]; index[a] = index[b]; index[b] = i
        }
    }

    fun isRepeat(a: FaceVec, b: FaceVec): Boolean = Embeddings.cosine(a.embedding, b.embedding) >= REPEAT

    class Params(
        val assign: Float = ASSIGN,
        val merge: Float = MERGE,
        val assignUnclear: Float = ASSIGN_UNCLEAR,
        val mergeLarge: Float = MERGE_LARGE,
    ) {
        /**
         * Average similarity needed to merge groups of [a] and [b] faces: [merge] while the
         * smaller has up to [MERGE_SIZE] faces, then sliding towards [mergeLarge].
         */
        fun mergeFor(a: Int, b: Int): Float {
            val small = minOf(a, b).coerceAtLeast(1)
            return mergeLarge + (merge - mergeLarge) * minOf(1f, MERGE_SIZE / small)
        }

        /** The lowest bar any merge can have. */
        val mergeFloor: Float get() = minOf(merge, mergeLarge)
    }

    /**
     * Adds [faces] to [groups], photo by photo. Within a photo the most similar face–person
     * pairs are taken first and each person is used at most once. Faces that fit nobody start a
     * new group (id from [newId]), unless they aren't clear: those stay ungrouped.
     * [rejected] maps a face id to people it must not join.
     * Returns the groups that changed or were created.
     */
    fun assign(
        groups: MutableList<Group>,
        faces: List<FaceVec>,
        rejected: Map<Long, Set<Long>> = emptyMap(),
        params: Params = Params(),
        newId: () -> Long,
    ): Set<Group> {
        val changed = LinkedHashSet<Group>()
        for ((mediaId, photoFaces) in faces.groupBy { it.mediaId }) {
            class Match(val face: FaceVec, val group: Group, val score: Float)
            val matches = ArrayList<Match>()
            for (face in photoFaces) {
                val no = rejected[face.id].orEmpty()
                val bar = if (face.clear) params.assign else params.assignUnclear
                for (g in groups) {
                    if (g.conflicts(face) || g.id in no || g.clashes(face)) continue
                    val score = g.meanSimilarity(face.embedding)
                    if (score >= bar) matches += Match(face, g, score)
                }
            }
            matches.sortByDescending { it.score }
            val placed = HashSet<Long>()
            for (m in matches) {
                if (m.face.id in placed || m.group.conflicts(m.face)) continue
                m.group.add(m.face)
                placed += m.face.id
                changed += m.group
            }
            for (face in photoFaces) if (face.id !in placed && face.clear) {
                val g = Group(newId(), false, face.embedding.size)
                g.add(face)
                groups += g
                changed += g
            }
        }
        return changed
    }

    /** Average similarity over every pair of faces across the two groups. */
    fun meanLink(a: Group, b: Group): Float =
        if (a.count == 0 || b.count == 0) 0f else Embeddings.cosine(a.sum, b.sum) / (a.count.toFloat() * b.count)

    private fun blocked(a: Group, b: Group, rejected: Map<Long, Set<Long>>): Boolean {
        if (a.named && b.named) return true
        if (a.conflicts(b) || a.clashes(b)) return true
        if (rejected.isNotEmpty()) {
            if (a.members.any { b.id in rejected[it.id].orEmpty() }) return true
            if (b.members.any { a.id in rejected[it.id].orEmpty() }) return true
        }
        return false
    }

    /**
     * Merges among [groups], closest pair first: (from → into). Pairs are re-tested after every
     * merge. With [focus], only pairs involving one of those groups are considered (the rest were
     * already checked when they last changed).
     */
    fun planMerges(
        groups: List<Group>,
        rejected: Map<Long, Set<Long>> = emptyMap(),
        params: Params = Params(),
        focus: Set<Group>? = null,
    ): List<Pair<Group, Group>> {
        class Candidate(val a: Group, val b: Group, val score: Float)
        val candidates = ArrayList<Candidate>()
        for (i in groups.indices) for (j in i + 1 until groups.size) {
            val a = groups[i]
            val b = groups[j]
            if (focus != null && a !in focus && b !in focus) continue
            val score = meanLink(a, b)
            if (score >= params.mergeFor(a.count, b.count) && !blocked(a, b, rejected)) candidates += Candidate(a, b, score)
        }
        candidates.sortByDescending { it.score }
        val mergedInto = HashMap<Group, Group>()
        fun root(g: Group): Group {
            var x = g
            while (true) x = mergedInto[x] ?: return x
        }
        val merges = ArrayList<Pair<Group, Group>>()
        for (c in candidates) {
            val a = root(c.a)
            val b = root(c.b)
            if (a === b || blocked(a, b, rejected) || meanLink(a, b) < params.mergeFor(a.count, b.count)) continue
            val (from, into) = keepOf(a, b)
            into.absorb(from)
            mergedInto[from] = into
            merges += from to into
        }
        return merges
    }

    /**
     * (from, into): keep the named one, else an existing person over a new group (so the
     * person's row, hidden flag and "not this person" answers stay), else the bigger one.
     */
    private fun keepOf(a: Group, b: Group): Pair<Group, Group> = when {
        a.named -> b to a
        b.named -> a to b
        a.id > 0 && b.id <= 0 -> b to a
        b.id > 0 && a.id <= 0 -> a to b
        a.count >= b.count -> b to a
        else -> a to b
    }

    /**
     * Groups [faces] from scratch by average linkage: one group per face, then the closest pair
     * of groups is merged while their average similarity is at least [Params.mergeFor] their sizes.
     * Two groups can only reach that average if some pair of their faces does, so only face pairs
     * at or above the lowest bar are ever looked at; averages come exactly from the embedding sums.
     * Faces that aren't clear take no part; afterwards they join a person only if very close.
     */
    fun groupAll(all: List<FaceVec>, params: Params = Params()): List<Group> {
        val faces = all.filter { it.clear }
        val result = linkage(faces, params).toMutableList()
        val unclear = all.filter { !it.clear }
        if (unclear.isNotEmpty()) {
            var next = -(all.size + 1L)
            assign(result, unclear, params = params) { next-- }
        }
        return result
    }

    private fun linkage(faces: List<FaceVec>, params: Params): List<Group> {
        val n = faces.size
        if (n == 0) return emptyList()
        val groups = arrayOfNulls<Group>(n)
        val version = IntArray(n)
        val neighbors = Array(n) { HashSet<Int>() }
        class Entry(val score: Float, val a: Int, val b: Int, val va: Int, val vb: Int)
        val heap = java.util.PriorityQueue<Entry>(compareByDescending { it.score })
        for (i in 0 until n) {
            groups[i] = Group(-(i + 1L), false, faces[i].embedding.size).apply { add(faces[i]) }
        }
        // Each face keeps only its [MAX_LINKS] closest candidates: one person in thousands of photos
        // would otherwise make millions of pairs (and run out of memory). The pairs dropped are that
        // person's weakest; the group still meets them through the links its members keep.
        val links = Array(n) { TopLinks(MAX_LINKS) }
        for (i in 0 until n) {
            val ei = faces[i].embedding
            for (j in i + 1 until n) {
                val s = Embeddings.cosine(ei, faces[j].embedding)
                if (faces[i].mediaId == faces[j].mediaId && s < REPEAT) continue
                if (s >= params.mergeFloor) {
                    links[i].offer(s, j)
                    links[j].offer(s, i)
                }
            }
        }
        for (i in 0 until n) {
            val li = links[i]
            for (k in 0 until li.size) {
                val j = li.index[k]
                // A pair both faces kept is added once, by the lower index.
                if (j < i && links[j].has(i)) continue
                neighbors[i] += j
                neighbors[j] += i
                heap += Entry(li.score[k], minOf(i, j), maxOf(i, j), 0, 0)
            }
        }
        while (heap.isNotEmpty()) {
            val e = heap.poll()!!
            val a = groups[e.a] ?: continue
            val b = groups[e.b] ?: continue
            if (version[e.a] != e.va || version[e.b] != e.vb) continue
            if (a.conflicts(b) || a.clashes(b)) continue
            // Too far for groups this size. Stays a neighbour: re-tested when either side grows.
            if (e.score < params.mergeFor(a.count, b.count)) continue
            // Keep the bigger group's slot; the other slot dies.
            val (keep, drop) = if (a.count >= b.count) e.a to e.b else e.b to e.a
            groups[keep]!!.absorb(groups[drop]!!)
            groups[drop] = null
            version[keep]++
            for (c in neighbors[drop]) {
                if (c == keep) continue
                neighbors[c] -= drop
                neighbors[c] += keep
                neighbors[keep] += c
            }
            neighbors[keep] -= drop
            neighbors[drop].clear()
            val g = groups[keep]!!
            for (c in neighbors[keep]) {
                val other = groups[c] ?: continue
                val s = meanLink(g, other)
                if (s >= params.mergeFloor) heap += Entry(s, keep, c, version[keep], version[c])
            }
        }
        return groups.filterNotNull()
    }

    /**
     * After regrouping from scratch, which old person each new group continues, so names, hidden
     * flags and "not this person" answers survive: largest overlap first, each old person once.
     * Faces the user said are not that person count against it. People in [preferred] (named
     * or hidden: the user's own work) pick first, so a name is never lost to an unnamed duplicate.
     * Returns new-group index → old person id.
     */
    fun inherit(
        newGroups: List<Group>,
        oldPersonOf: Map<Long, Long>,
        rejected: Map<Long, Set<Long>> = emptyMap(),
        preferred: Set<Long> = emptySet(),
    ): Map<Int, Long> {
        class Overlap(val group: Int, val person: Long, val faces: Int)
        val overlaps = ArrayList<Overlap>()
        newGroups.forEachIndexed { i, g ->
            val against = HashMap<Long, Int>()
            g.members.forEach { f -> rejected[f.id]?.forEach { against.merge(it, 1, Int::plus) } }
            g.members.mapNotNull { oldPersonOf[it.id] }.groupingBy { it }.eachCount()
                .forEach { (person, n) ->
                    val score = n - 2 * (against[person] ?: 0)
                    if (score > 0) overlaps += Overlap(i, person, score)
                }
        }
        overlaps.sortWith(compareByDescending<Overlap> { it.person in preferred }.thenByDescending { it.faces })
        val result = HashMap<Int, Long>()
        val used = HashSet<Long>()
        for (o in overlaps) {
            if (o.group in result || o.person in used) continue
            result[o.group] = o.person
            used += o.person
        }
        return result
    }
}
