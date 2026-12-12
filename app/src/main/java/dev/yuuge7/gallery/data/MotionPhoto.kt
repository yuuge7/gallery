package dev.yuuge7.gallery.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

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

    fun isFlagged(head: ByteArray): Boolean = FLAG.containsMatchIn(String(head, Charsets.ISO_8859_1))

    private val FLAG = Regex("""(MotionPhoto|MicroVideo)(="1"|>1<)""")
    private val MICRO_OFFSET = Regex("""MicroVideoOffset(?:="|>)(\d+)""")
    private val ITEM = Regex("""<[\w-]*:?Item\b([^>]*)/?>""")
    private val SEMANTIC_MOTION = Regex("""Semantic="MotionPhoto"""")
    private val LENGTH = Regex("""Length="(\d+)"""")

    private val MOTION_MIMES = setOf("image/jpeg", "image/heic", "image/heif")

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
                return@withContext null
            }
            val bytes = resolver.openInputStream(item.uri)?.use { it.readBytes() } ?: return@withContext null
            val size = bytes.size.toLong()
            val start = locate(head, size) { off, len ->
                if (off < 0 || off + len > size) null else bytes.copyOfRange(off.toInt(), (off + len).toInt())
            } ?: findFtyp(bytes, from = minOf(bytes.size, 1024))
            if (start == null || start <= 0 || start >= size - 8) {
                none.createNewFile()
                return@withContext null
            }
            // Old versions of this photo's video are of no use any more.
            dir.listFiles { f -> f.name.startsWith("${item.id}-") && f != out }?.forEach { it.delete() }
            out.outputStream().use { it.write(bytes, start.toInt(), (size - start).toInt()) }
            trim(dir)
            out
        } catch (e: Exception) {
            Log.w("MotionPhoto", "Couldn't read motion of ${item.id}", e)
            null
        }
    }

    /** Keeps the cache to the most recently made ~40 videos. */
    private fun trim(dir: File) {
        val files = dir.listFiles { f -> f.name.endsWith(".mp4") } ?: return
        if (files.size <= 40) return
        files.sortedBy { it.lastModified() }.take(files.size - 40).forEach { it.delete() }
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
