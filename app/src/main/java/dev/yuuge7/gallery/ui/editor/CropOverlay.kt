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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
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
        // A side can be shorter than MIN_SIZE already (a thin ratio crop kept through Rotate): the
        // ranges must never be empty, or coerceIn throws mid-drag.
        l = l.coerceIn(0f, max(0f, rr - MIN_SIZE))
        t = t.coerceIn(0f, max(0f, b - MIN_SIZE))
        rr = rr.coerceIn(min(l + MIN_SIZE, 1f), 1f)
        b = b.coerceIn(min(t + MIN_SIZE, 1f), 1f)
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
        // Neither side smaller than MIN_SIZE, unless the locked ratio can't fit that at all (a 9:16
        // crop of a long panorama is narrower than MIN_SIZE): then the largest that fits.
        val hi = min(maxW, maxH * ratio)
        val lo = min(max(MIN_SIZE, MIN_SIZE * ratio), hi)
        width = width.coerceIn(lo, hi)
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

    /**
     * [r] grown or shrunk by [factor] about its center, ratio kept, within the image and no smaller
     * than the minimum. For the accessibility actions, which can't drag a handle.
     */
    fun scale(r: Rect, factor: Float): Rect {
        val maxF = min(1f / r.width, 1f / r.height)
        val minF = max(MIN_SIZE / r.width, MIN_SIZE / r.height).coerceAtMost(maxF)
        val f = factor.coerceIn(minF, maxF)
        val w = r.width * f
        val h = r.height * f
        val l = (r.center.x - w / 2).coerceIn(0f, 1f - w)
        val t = (r.center.y - h / 2).coerceIn(0f, 1f - h)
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
            // The handles take drags only: TalkBack and switch access users get actions instead.
            .semantics {
                contentDescription = "Crop frame"
                customActions = listOf(
                    CustomAccessibilityAction("Make crop smaller") { onChange(CropMath.scale(current, 0.85f)); true },
                    CustomAccessibilityAction("Make crop larger") { onChange(CropMath.scale(current, 1f / 0.85f)); true },
                    CustomAccessibilityAction("Move crop left") { onChange(CropMath.drag(current, CropHandle.Move, -0.05f, 0f, null)); true },
                    CustomAccessibilityAction("Move crop right") { onChange(CropMath.drag(current, CropHandle.Move, 0.05f, 0f, null)); true },
                    CustomAccessibilityAction("Move crop up") { onChange(CropMath.drag(current, CropHandle.Move, 0f, -0.05f, null)); true },
                    CustomAccessibilityAction("Move crop down") { onChange(CropMath.drag(current, CropHandle.Move, 0f, 0.05f, null)); true },
                )
            }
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
