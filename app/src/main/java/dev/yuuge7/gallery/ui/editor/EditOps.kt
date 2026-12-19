package dev.yuuge7.gallery.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Vignette
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.core.graphics.createBitmap

enum class Adjust(val label: String, val icon: ImageVector) {
    Brightness("Brightness", Icons.Outlined.BrightnessMedium),
    Contrast("Contrast", Icons.Outlined.Contrast),
    Saturation("Saturation", Icons.Outlined.Palette),
    Warmth("Warmth", Icons.Outlined.Thermostat),
    Tint("Tint", Icons.Outlined.InvertColors),
    Vignette("Vignette", Icons.Outlined.Vignette),
}

/** Preset looks, each a color matrix blended in by the filter strength. */
enum class Filter(val label: String) {
    None("None"),
    Vivid("Vivid"),
    Warm("Warm"),
    Cool("Cool"),
    Fade("Fade"),
    Retro("Retro"),
    Dusk("Dusk"),
    Frost("Frost"),
    Sepia("Sepia"),
    Mono("Mono"),
    Noir("Noir"),
    ;

    fun matrix(): ColorMatrix = when (this) {
        None -> ColorMatrix()
        Vivid -> saturation(1.35f).post(contrast(1.1f))
        Warm -> scale(1.08f, 1.0f, 0.88f).post(saturation(1.1f))
        Cool -> scale(0.92f, 1.0f, 1.1f)
        Fade -> contrast(0.8f).post(offset(18f)).post(saturation(0.85f))
        Retro -> scale(1.05f, 1.0f, 0.82f).post(contrast(0.88f)).post(offset(12f))
        Dusk -> scale(1.06f, 0.94f, 1.04f).post(saturation(0.9f)).post(contrast(1.05f))
        Frost -> scale(0.95f, 1.0f, 1.08f).post(saturation(0.75f)).post(offset(10f))
        Sepia -> ColorMatrix(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        Mono -> saturation(0f)
        Noir -> saturation(0f).post(contrast(1.35f))
    }
}

/** Everything the editor changes; applied the same way to the preview and the saved file. */
data class EditParams(
    val quarterTurns: Int = 0,
    val flip: Boolean = false,
    /** Normalized crop in the rotated image. */
    val crop: Rect = Rect(0f, 0f, 1f, 1f),
    val adjust: Map<Adjust, Float> = emptyMap(),
    val filter: Filter = Filter.None,
    val filterStrength: Float = 1f,
) {
    val isIdentity: Boolean
        get() = quarterTurns % 4 == 0 && !flip && crop == Rect(0f, 0f, 1f, 1f) &&
            adjust.values.all { it == 0f } && filter == Filter.None

    fun value(a: Adjust) = adjust[a] ?: 0f

    /** As a plain string, kept across process death while the editor is open (see [decode]). */
    fun encode(): String = listOf(
        quarterTurns.toString(),
        if (flip) "1" else "0",
        "${crop.left},${crop.top},${crop.right},${crop.bottom}",
        adjust.entries.joinToString(",") { "${it.key.name}=${it.value}" },
        filter.name,
        filterStrength.toString(),
    ).joinToString(";")

    companion object {
        /** Null for anything [encode] didn't make; unknown adjustments or filters are dropped. */
        fun decode(value: String?): EditParams? = runCatching {
            val p = value!!.split(';')
            val c = p[2].split(',').map { it.toFloat() }
            val crop = Rect(c[0], c[1], c[2], c[3])
            require(crop.left >= 0f && crop.top >= 0f && crop.right <= 1f && crop.bottom <= 1f && crop.width > 0f && crop.height > 0f)
            EditParams(
                quarterTurns = p[0].toInt(),
                flip = p[1] == "1",
                crop = crop,
                adjust = p[3].split(',').filter { it.isNotEmpty() }.mapNotNull { e ->
                    val a = runCatching { Adjust.valueOf(e.substringBefore('=')) }.getOrNull() ?: return@mapNotNull null
                    a to e.substringAfter('=').toFloat().coerceIn(-1f, 1f)
                }.toMap(),
                filter = runCatching { Filter.valueOf(p[4]) }.getOrDefault(Filter.None),
                filterStrength = p[5].toFloat().coerceIn(0f, 1f),
            )
        }.getOrNull()
    }
}

object EditOps {
    /** Full-size bitmaps alive at once while [render] runs (see there), plus headroom. */
    private const val RENDER_COPIES = 2.5

    /**
     * Longest side to decode a [width]×[height] photo at for saving: full size when the heap can
     * hold the render, else as large as fits. [freeBytes] is the memory the render may use.
     */
    fun saveDecodeSide(width: Int, height: Int, freeBytes: Long): Int {
        if (width <= 0 || height <= 0) return 4096
        val budgetPixels = (freeBytes * 0.8 / (4 * RENDER_COPIES)).coerceAtLeast(1.0)
        val pixels = width.toDouble() * height
        val scale = minOf(1.0, kotlin.math.sqrt(budgetPixels / pixels))
        return (maxOf(width, height) * scale).toInt().coerceAtLeast(1)
    }

    /** Combined color matrix: filter (blended by strength) then adjustments. */
    fun colorMatrix(p: EditParams): ColorMatrix {
        val m = blend(ColorMatrix(), p.filter.matrix(), p.filterStrength)
        val b = p.value(Adjust.Brightness)
        val c = p.value(Adjust.Contrast)
        val s = p.value(Adjust.Saturation)
        val w = p.value(Adjust.Warmth)
        val t = p.value(Adjust.Tint)
        if (b != 0f) m.post(offset(b * 70f))
        if (c != 0f) m.post(contrast(1f + c * 0.6f))
        if (s != 0f) m.post(saturation(1f + s))
        if (w != 0f) m.post(scale(1f + 0.12f * w, 1f, 1f - 0.12f * w))
        if (t != 0f) m.post(scale(1f + 0.06f * t, 1f - 0.1f * t, 1f + 0.06f * t))
        return m
    }

    /** Rotation clockwise in quarter turns, then a horizontal mirror of the rotated view. */
    fun transform(src: Bitmap, quarterTurns: Int, flip: Boolean): Bitmap {
        val turns = ((quarterTurns % 4) + 4) % 4
        if (turns == 0 && !flip) return src
        val m = Matrix()
        m.postRotate(90f * turns)
        if (flip) m.postScale(-1f, 1f)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    fun crop(src: Bitmap, crop: Rect): Bitmap {
        if (crop == Rect(0f, 0f, 1f, 1f)) return src
        val (l, t, w, h) = cropPixels(src.width, src.height, crop)
        return Bitmap.createBitmap(src, l, t, w, h)
    }

    /**
     * Pixel box (left, top, width, height) of a normalized [crop] on a [width]×[height] image.
     * Width and height are rounded as sizes, not as two rounded edges, so a square crop comes
     * out exactly square instead of a pixel off.
     */
    fun cropPixels(width: Int, height: Int, crop: Rect): List<Int> {
        val w = (crop.width * width).roundToInt().coerceIn(1, width)
        val h = (crop.height * height).roundToInt().coerceIn(1, height)
        val l = (crop.left * width).roundToInt().coerceIn(0, width - w)
        val t = (crop.top * height).roundToInt().coerceIn(0, height - h)
        return listOf(l, t, w, h)
    }

    /**
     * Full render for saving. Takes ownership of [src]: every intermediate bitmap is recycled as soon
     * as the next step has been made from it, so at most two full-size bitmaps exist at a time.
     */
    fun render(src: Bitmap, p: EditParams): Bitmap {
        val turned = transform(src, p.quarterTurns, p.flip)
        if (turned !== src) src.recycle()
        val geometry = crop(turned, p.crop)
        if (geometry !== turned) turned.recycle()
        val out = createBitmap(geometry.width, geometry.height)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(colorMatrix(p)) }
        canvas.drawBitmap(geometry, 0f, 0f, paint)
        // A new bitmap counts as see-through: say when it isn't, saveEdited picks the format by it.
        out.setHasAlpha(geometry.hasAlpha())
        geometry.recycle()
        val v = p.value(Adjust.Vignette)
        if (v != 0f) drawVignette(canvas, out.width.toFloat(), out.height.toFloat(), v)
        return out
    }

    fun drawVignette(canvas: Canvas, w: Float, h: Float, amount: Float) {
        val radius = max(w, h) * 0.75f
        val edge = if (amount > 0) android.graphics.Color.argb((amount * 200).roundToInt(), 0, 0, 0)
        else android.graphics.Color.argb((-amount * 200).roundToInt(), 255, 255, 255)
        val paint = Paint().apply {
            shader = RadialGradient(
                w / 2, h / 2, radius,
                intArrayOf(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT, edge),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun blend(a: ColorMatrix, b: ColorMatrix, t: Float): ColorMatrix {
        val x = a.array
        val y = b.array
        return ColorMatrix(FloatArray(20) { x[it] + (y[it] - x[it]) * t })
    }
}

private fun ColorMatrix.post(other: ColorMatrix): ColorMatrix = apply { postConcat(other) }

private fun saturation(s: Float) = ColorMatrix().apply { setSaturation(s) }

private fun scale(r: Float, g: Float, b: Float) = ColorMatrix().apply { setScale(r, g, b, 1f) }

private fun offset(v: Float) = ColorMatrix(
    floatArrayOf(
        1f, 0f, 0f, 0f, v,
        0f, 1f, 0f, 0f, v,
        0f, 0f, 1f, 0f, v,
        0f, 0f, 0f, 1f, 0f,
    )
)

private fun contrast(c: Float): ColorMatrix {
    val t = 128f * (1f - c)
    return ColorMatrix(
        floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f,
        )
    )
}
