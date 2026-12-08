package dev.yuuge7.gallery.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.min

enum class CropHandle { None, Move, TopLeft, TopRight, BottomLeft, BottomRight, Left, Top, Right, Bottom }

private const val MIN_SIZE = 0.08f

object CropMath {
    /** Picks the handle under [p] (pixels) for crop [r] (normalized) on a [w]×[h] image. */
    fun pick(p: Offset, r: Rect, w: Float, h: Float, radius: Float): CropHandle {
        val px = Rect(r.left * w, r.top * h, r.right * w, r.bottom * h)
        fun near(x: Float, y: Float) = abs(p.x - x) <= radius && abs(p.y - y) <= radius
        return when {
            near(px.left, px.top) -> CropHandle.TopLeft
            near(px.right, px.top) -> CropHandle.TopRight
            near(px.left, px.bottom) -> CropHandle.BottomLeft
            near(px.right, px.bottom) -> CropHandle.BottomRight
            abs(p.x - px.left) <= radius && p.y in px.top..px.bottom -> CropHandle.Left
            abs(p.x - px.right) <= radius && p.y in px.top..px.bottom -> CropHandle.Right
            abs(p.y - px.top) <= radius && p.x in px.left..px.right -> CropHandle.Top
            abs(p.y - px.bottom) <= radius && p.x in px.left..px.right -> CropHandle.Bottom
            px.contains(p) -> CropHandle.Move
            else -> CropHandle.None
        }
    }

    /**
     * Moves [handle] by a normalized delta. [ratio] is the locked width/height in
     * normalized units (target aspect ÷ image aspect), or null for free crop.
     */
    fun drag(r: Rect, handle: CropHandle, dx: Float, dy: Float, ratio: Float?): Rect {
        if (handle == CropHandle.Move) {
            val mx = dx.coerceIn(-r.left, 1f - r.right)
            val my = dy.coerceIn(-r.top, 1f - r.bottom)
            return r.translate(mx, my)
        }
        if (ratio != null) return dragLocked(r, handle, dx, ratio)
        var l = r.left
        var t = r.top
        var rr = r.right
        var b = r.bottom
        when (handle) {
            CropHandle.TopLeft -> { l += dx; t += dy }
            CropHandle.TopRight -> { rr += dx; t += dy }
            CropHandle.BottomLeft -> { l += dx; b += dy }
            CropHandle.BottomRight -> { rr += dx; b += dy }
            CropHandle.Left -> l += dx
            CropHandle.Right -> rr += dx
            CropHandle.Top -> t += dy
            CropHandle.Bottom -> b += dy
            else -> Unit
        }
        l = l.coerceIn(0f, rr - MIN_SIZE)
        t = t.coerceIn(0f, b - MIN_SIZE)
        rr = rr.coerceIn(l + MIN_SIZE, 1f)
        b = b.coerceIn(t + MIN_SIZE, 1f)
        return Rect(l, t, rr, b)
    }

    /** Corner drags keep the ratio, anchored at the opposite corner; edges do nothing. */
    private fun dragLocked(r: Rect, handle: CropHandle, dx: Float, ratio: Float): Rect {
        val growRight = handle == CropHandle.TopRight || handle == CropHandle.BottomRight
        val growDown = handle == CropHandle.BottomLeft || handle == CropHandle.BottomRight
        if (handle !in listOf(CropHandle.TopLeft, CropHandle.TopRight, CropHandle.BottomLeft, CropHandle.BottomRight)) return r
        val anchorX = if (growRight) r.left else r.right
        val anchorY = if (growDown) r.top else r.bottom
        var width = r.width + if (growRight) dx else -dx
        val maxW = if (growRight) 1f - anchorX else anchorX
        val maxH = if (growDown) 1f - anchorY else anchorY
        width = width.coerceIn(MIN_SIZE, min(maxW, maxH * ratio))
        val height = width / ratio
        val l = if (growRight) anchorX else anchorX - width
        val t = if (growDown) anchorY else anchorY - height
        return Rect(l, t, l + width, t + height)
    }

    /** Largest centered rect with the given normalized ratio. */
    fun fit(ratio: Float): Rect {
        val (w, h) = if (ratio >= 1f) 1f to 1f / ratio else ratio to 1f
        val l = (1f - w) / 2
        val t = (1f - h) / 2
        return Rect(l, t, l + w, t + h)
    }

    fun rotateClockwise(r: Rect) = Rect(1f - r.bottom, r.left, 1f - r.top, r.right)
    fun mirror(r: Rect) = Rect(1f - r.right, r.top, 1f - r.left, r.bottom)
}

@Composable
fun CropOverlay(crop: Rect, ratio: Float?, onChange: (Rect) -> Unit, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(crop)
    val currentRatio by rememberUpdatedState(ratio)
    var dragging by remember { mutableStateOf(false) }
    Canvas(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                var handle = CropHandle.None
                detectDragGestures(
                    onDragStart = { pos ->
                        handle = CropMath.pick(pos, current, size.width.toFloat(), size.height.toFloat(), 28.dp.toPx())
                        dragging = handle != CropHandle.None
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, amount ->
                    if (handle == CropHandle.None) return@detectDragGestures
                    change.consume()
                    onChange(
                        CropMath.drag(current, handle, amount.x / size.width, amount.y / size.height, currentRatio)
                    )
                }
            }
    ) {
        val w = size.width
        val h = size.height
        val r = Rect(crop.left * w, crop.top * h, crop.right * w, crop.bottom * h)
        val dim = Color.Black.copy(alpha = 0.6f)
        drawRect(dim, Offset.Zero, Size(w, r.top))
        drawRect(dim, Offset(0f, r.bottom), Size(w, h - r.bottom))
        drawRect(dim, Offset(0f, r.top), Size(r.left, r.height))
        drawRect(dim, Offset(r.right, r.top), Size(w - r.right, r.height))
        drawRect(Color.White, r.topLeft, r.size, style = Stroke(1.dp.toPx()))
        if (dragging) {
            val grid = Color.White.copy(alpha = 0.6f)
            for (i in 1..2) {
                val x = r.left + r.width * i / 3
                val y = r.top + r.height * i / 3
                drawLine(grid, Offset(x, r.top), Offset(x, r.bottom), 1.dp.toPx())
                drawLine(grid, Offset(r.left, y), Offset(r.right, y), 1.dp.toPx())
            }
        }
        val len = 20.dp.toPx()
        val sw = 3.dp.toPx()
        fun corner(x: Float, y: Float, sx: Float, sy: Float) {
            drawLine(Color.White, Offset(x, y), Offset(x + len * sx, y), sw)
            drawLine(Color.White, Offset(x, y), Offset(x, y + len * sy), sw)
        }
        corner(r.left, r.top, 1f, 1f)
        corner(r.right, r.top, -1f, 1f)
        corner(r.left, r.bottom, 1f, -1f)
        corner(r.right, r.bottom, -1f, -1f)
    }
}
