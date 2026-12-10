package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.faces.FaceEmbedder
import dev.yuuge7.gallery.data.faces.FaceGrouping
import dev.yuuge7.gallery.data.faces.FaceQuality
import dev.yuuge7.gallery.data.faces.FaceVec
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File

/**
 * Replays grouping on faces exported from a device database, for tuning thresholds:
 *   ./gradlew testDebugUnitTest --tests '*FaceGroupingReplay*' -Pfaces.replay=<dir>
 * <dir>/faces.bin holds records of (id: i64, mediaId: i64, personId: i64 or -1, sharpness: f32,
 * DIM × f32), big-endian; DIM is FaceEmbedder.DIM unless -Pfaces.dim says otherwise.
 * Writes <dir>/groups.csv (faceId,group). Skipped when no export is given.
 */
class FaceGroupingReplay {
    @Test
    fun replay() {
        val dir = System.getProperty("faces.replay")?.let(::File)
        assumeTrue(dir != null && File(dir, "faces.bin").isFile)
        val faces = ArrayList<FaceVec>()
        val dim = System.getProperty("faces.dim")?.toInt() ?: FaceEmbedder.DIM
        DataInputStream(File(dir, "faces.bin").inputStream().buffered()).use { input ->
            while (input.available() > 0) {
                val id = input.readLong()
                val mediaId = input.readLong()
                input.readLong()
                val sharpness = input.readFloat()
                faces += FaceVec(id, mediaId, FloatArray(dim) { input.readFloat() }, FaceQuality.isClear(sharpness))
            }
        }
        val start = System.nanoTime()
        // Optional overrides: -Pfaces.params=assign,merge,assignUnclear,mergeLarge
        val p = System.getProperty("faces.params")?.split(",")?.map { it.trim().toFloat() }
        val d = FaceGrouping.Params()
        val params = if (p == null) d else FaceGrouping.Params(
            p[0], p[1], p.getOrNull(2) ?: d.assignUnclear, p.getOrNull(3) ?: d.mergeLarge,
        )
        val groups = FaceGrouping.groupAll(faces, params)
        val ms = (System.nanoTime() - start) / 1_000_000
        val sizes = groups.map { it.media.size }.sortedDescending()
        println("faces=${faces.size} unclear=${faces.count { !it.clear }} grouped=${groups.sumOf { it.count }} groups=${groups.size} shown(>=2 photos)=${sizes.count { it >= 2 }} ms=$ms")
        println("largest: ${sizes.take(25)}")
        File(dir!!, System.getProperty("faces.out") ?: "groups.csv").printWriter().use { out ->
            groups.forEachIndexed { i, g -> g.members.forEach { out.println("${it.id},$i") } }
        }
    }
}
