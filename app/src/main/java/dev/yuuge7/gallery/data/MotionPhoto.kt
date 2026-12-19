package dev.yuuge7.gallery.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Motion photos: a still photo (JPEG or HEIC) with a short video appended to the end of the same
 * file. Cameras mark them in the XMP metadata near the start of the file:
 *  - the current format: `Camera:MotionPhoto="1"` plus a container directory whose MotionPhoto
 *    item gives the video's `Length` in bytes (it is the last thing in the file);
 *  - the older one: `MicroVideo="1"` with `MicroVideoOffset`, the video's length from the end.
 * Some phones mark the photo but leave out the length; then the video's "ftyp" box is looked for.
 */
object MotionPhoto {
    /** Enough of the file to hold the XMP block of any camera. */
    const val HEAD_BYTES = 128 * 1024

    /**
     * Where the video starts in a file of [size] bytes whose first bytes are [head], or null when
     * the file isn't a motion photo. [readAt] reads bytes at an offset, to check what was found.
     */
    fun locate(head: ByteArray, size: Long, readAt: (offset: Long, length: Int) -> ByteArray?): Long? {
        val xmp = String(head, Charsets.ISO_8859_1)
        val flagged = FLAG.containsMatchIn(xmp)
        if (!flagged) return null
        val candidates = buildList {
            MICRO_OFFSET.find(xmp)?.groupValues?.get(1)?.toLongOrNull()?.let { add(size - it) }
            for (item in ITEM.findAll(xmp)) {
                val attrs = item.groupValues[1]
                if (!SEMANTIC_MOTION.containsMatchIn(attrs)) continue
                LENGTH.find(attrs)?.groupValues?.get(1)?.toLongOrNull()?.let { add(size - it) }
            }
        }
        for (start in candidates) if (start in 1 until size - 8 && isMp4At(start, readAt)) return start
        return null
    }

    /** Whether an ISO base media file ("....ftyp") starts at [offset]. */
    private fun isMp4At(offset: Long, readAt: (Long, Int) -> ByteArray?): Boolean {
        val b = readAt(offset, 8) ?: return false
        return b.size == 8 && b[4] == 'f'.code.toByte() && b[5] == 't'.code.toByte() &&
            b[6] == 'y'.code.toByte() && b[7] == 'p'.code.toByte()
    }

    /**
     * Last resort for a flagged photo without a usable length: the first "ftyp" box after the
     * photo's own data, searched from [from] in [bytes] (the whole file).
     */
    fun findFtyp(bytes: ByteArray, from: Int): Long? {
        var i = maxOf(from, 4)
        while (i + 4 <= bytes.size) {
            if (bytes[i] == 'f'.code.toByte() && bytes[i + 1] == 't'.code.toByte() &&
                bytes[i + 2] == 'y'.code.toByte() && bytes[i + 3] == 'p'.code.toByte()
            ) {
                val boxSize = ((bytes[i - 4].toInt() and 0xFF) shl 24) or ((bytes[i - 3].toInt() and 0xFF) shl 16) or
                    ((bytes[i - 2].toInt() and 0xFF) shl 8) or (bytes[i - 1].toInt() and 0xFF)
                if (boxSize in 8..256) return (i - 4).toLong()
            }
            i++
        }
        return null
    }

    /**
     * [findFtyp] over a file of [size] bytes read a chunk at a time through [readAt], so a huge
     * photo is never held in memory whole.
     */
    fun scanFtyp(size: Long, from: Long, readAt: (offset: Long, length: Int) -> ByteArray?): Long? {
        var pos = from
        while (pos < size) {
            // A few bytes of overlap: a box whose size field or name straddles two chunks is still found.
            val start = maxOf(0L, pos - 7)
            val len = minOf(SCAN_CHUNK.toLong(), size - start).toInt()
            if (len < 8) return null
            val chunk = readAt(start, len) ?: return null
            findFtyp(chunk, from = 4)?.let { return start + it }
            pos = start + len
        }
        return null
    }

    private const val SCAN_CHUNK = 1 shl 20

    fun isFlagged(head: ByteArray): Boolean = FLAG.containsMatchIn(String(head, Charsets.ISO_8859_1))

    private val FLAG = Regex("""(MotionPhoto|MicroVideo)(="1"|>1<)""")
    private val MICRO_OFFSET = Regex("""MicroVideoOffset(?:="|>)(\d+)""")
    private val ITEM = Regex("""<[\w-]*:?Item\b([^>]*)/?>""")
    private val SEMANTIC_MOTION = Regex("""Semantic="MotionPhoto"""")
    private val LENGTH = Regex("""Length="(\d+)"""")

    /** Markers made since start; the cache is trimmed every so often as they pile up. */
    @Volatile private var markersMade = 0

    private val MOTION_MIMES = setOf("image/jpeg", "image/heic", "image/heif")
    private const val MAX_VIDEO_BYTES = 100L * 1024 * 1024
    private const val MAX_CACHE_BYTES = 300L * 1024 * 1024

    /**
     * The video of [item] copied to the app's cache (once per file version), or null when it has
     * none. Runs on the IO dispatcher.
     */
    suspend fun video(context: Context, item: MediaItem): File? = withContext(Dispatchers.IO) {
        if (item.isVideo || item.mimeType !in MOTION_MIMES || item.size <= 0) return@withContext null
        val dir = File(context.cacheDir, "motion").apply { mkdirs() }
        val out = File(dir, "${item.id}-${item.dateModified}.mp4")
        if (out.isFile && out.length() > 0) return@withContext out
        val none = File(dir, "${item.id}-${item.dateModified}.none")
        if (none.exists()) return@withContext null
        try {
            val resolver = context.contentResolver
            val head = resolver.openInputStream(item.uri)?.use { it.readUpTo(HEAD_BYTES) } ?: return@withContext null
            if (!isFlagged(head)) {
                none.createNewFile()
                if (++markersMade % 200 == 0) trim(dir)
                return@withContext null
            }
            // Random access: only the bytes looked at are read, never the whole (possibly huge) file.
            val pfd = resolver.openFileDescriptor(item.uri, "r") ?: return@withContext null
            pfd.use {
                FileInputStream(pfd.fileDescriptor).channel.use { channel ->
                    val size = channel.size()
                    val readAt = { off: Long, len: Int ->
                        if (off < 0 || len < 0 || off + len > size) null
                        else {
                            val buf = ByteBuffer.allocate(len)
                            var at = off
                            while (buf.hasRemaining()) {
                                val r = channel.read(buf, at)
                                if (r < 0) break
                                at += r
                            }
                            if (buf.hasRemaining()) null else buf.array()
                        }
                    }
                    val start = locate(head, size, readAt) ?: scanFtyp(size, from = minOf(size, 1024L), readAt)
                    // Real motion clips are a few seconds (a few MB). A claimed one far bigger is a
                    // broken or crafted file: never copy most of it into the cache.
                    if (start == null || start <= 0 || start >= size - 8 || size - start > MAX_VIDEO_BYTES) {
                        none.createNewFile()
                        return@withContext null
                    }
                    // Old versions of this photo's video are of no use any more.
                    // Temporary files are left alone: one may be another call's write of this video.
                    dir.listFiles { f -> f.name.startsWith("${item.id}-") && f != out && !f.name.endsWith(".tmp") }
                        ?.forEach { it.delete() }
                    // Written under a temporary name: a kill mid-write must not leave a cut-off video
                    // that the check above would serve from then on. Unique, so two calls for the same
                    // photo (the viewer and a neighbour page) don't truncate each other's copy.
                    val tmp = File(dir, "${out.name}.${System.nanoTime()}.tmp")
                    tmp.outputStream().channel.use { dst ->
                        var at = start
                        while (at < size) {
                            val n = channel.transferTo(at, size - at, dst)
                            if (n <= 0) break
                            at += n
                        }
                        check(at == size) { "Short copy" }
                    }
                    if (!tmp.renameTo(out)) {
                        tmp.delete()
                        if (!(out.isFile && out.length() > 0)) return@withContext null
                    }
                }
            }
            trim(dir)
            out
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MotionPhoto", "Couldn't read motion of ${item.id}", e)
            null
        }
    }

    /**
     * Keeps the cache to the most recently made ~40 videos and ~2000 "no video" markers (empty
     * files, one per photo version looked at), and drops temporary files a killed write left.
     */
    private fun trim(dir: File) {
        // Old ones only: a write still running (another photo) keeps its file.
        val stale = System.currentTimeMillis() - 10 * 60_000L
        dir.listFiles { f -> f.name.endsWith(".tmp") && f.lastModified() < stale }?.forEach { it.delete() }
        fun keep(suffix: String, max: Int) {
            val files = dir.listFiles { f -> f.name.endsWith(suffix) } ?: return
            if (files.size <= max) return
            files.sortedBy { it.lastModified() }.take(files.size - max).forEach { it.delete() }
        }
        keep(".mp4", 40)
        keep(".none", 2000)
        // And at most [MAX_CACHE_BYTES] of videos, oldest dropped first.
        val videos = dir.listFiles { f -> f.name.endsWith(".mp4") }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        videos.forEach { f ->
            total += f.length()
            if (total > MAX_CACHE_BYTES) f.delete()
        }
    }

    private fun InputStream.readUpTo(n: Int): ByteArray {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = read(buf, read, n - read)
            if (r < 0) break
            read += r
        }
        return buf.copyOf(read)
    }
}
