package dev.yuuge7.gallery.ui.viewer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/** Scale and pan of one photo page. The image is drawn fitted, then scaled about the center. */
@Stable
class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    private var container = Size.Zero
    private var content = Size.Zero

    val isZoomed: Boolean get() = scale > 1.01f

    fun setLayout(container: Size, aspect: Float) {
        this.container = container
        content = fitSize(container, aspect)
        // Turned or resized while zoomed: the old offset could leave the photo off-screen.
        val inside = clamp(offset, scale)
        if (inside != offset) offset = inside
    }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        val z = newScale / scale
        val center = Offset(container.width / 2, container.height / 2)
        val newOffset = offset * z + (centroid - center) * (1 - z) + pan
        scale = newScale
        offset = clamp(newOffset, newScale)
    }

    fun pan(delta: Offset) {
        offset = clamp(offset + delta, scale)
    }

    suspend fun toggle(tap: Offset) {
        if (isZoomed) {
            animateTo(1f, Offset.Zero)
        } else {
            val center = Offset(container.width / 2, container.height / 2)
            // Double-tap zooms so the tapped point fills the screen, like most photo apps.
            val fill = max(container.width / content.width, container.height / content.height)
            val target = max(DOUBLE_TAP_SCALE, fill).coerceAtMost(MAX_SCALE)
            animateTo(target, clamp((tap - center) * (1 - target), target))
        }
    }

    suspend fun reset() = animateTo(1f, Offset.Zero)

    fun snapReset() {
        scale = 1f
        offset = Offset.Zero
    }

    // A new animation (a quick second double-tap) cancels the running one instead of both
    // writing scale and offset every frame.
    private val animation = MutatorMutex()

    private suspend fun animateTo(targetScale: Float, targetOffset: Offset) = animation.mutate {
        val s0 = scale
        val o0 = offset
        val anim = Animatable(0f)
        anim.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) {
            scale = lerp(s0, targetScale, value)
            offset = lerp(o0, targetOffset, value)
        }
    }

    private fun clamp(o: Offset, s: Float): Offset {
        val maxX = max(0f, (content.width * s - container.width) / 2)
        val maxY = max(0f, (content.height * s - container.height) / 2)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 8f
        const val DOUBLE_TAP_SCALE = 2.5f

        fun fitSize(container: Size, aspect: Float): Size {
            if (container.width <= 0 || container.height <= 0 || aspect <= 0) return container
            return if (aspect > container.width / container.height) {
                Size(container.width, container.width / aspect)
            } else {
                Size(container.height * aspect, container.height)
            }
        }
    }
}

private enum class DragMode { Undecided, Transform, Pan, Vertical, Pager }

/**
 * Photo-viewer gestures on an untransformed container:
 * tap toggles chrome, double-tap zooms, pinch zooms, drag pans when zoomed,
 * vertical drag when not zoomed goes to the caller (dismiss / details),
 * horizontal drag when not zoomed is left for the pager.
 */
fun Modifier.viewerGestures(
    zoom: ZoomState,
    zoomEnabled: Boolean,
    scope: CoroutineScope,
    onTap: () -> Unit,
    onVerticalDrag: (Float) -> Unit,
    onVerticalDragEnd: (velocityY: Float) -> Unit,
): Modifier = this
    .pointerInput(zoomEnabled) {
        detectTapGestures(
            onTap = { onTap() },
            onDoubleTap = if (zoomEnabled) { pos -> scope.launch { zoom.toggle(pos) } } else null,
        )
    }
    .pointerInput(zoomEnabled) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var mode = DragMode.Undecided
            var accumulated = Offset.Zero
            var finished = false
            val slop = viewConfiguration.touchSlop
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2 && zoomEnabled &&
                        (mode == DragMode.Undecided || mode == DragMode.Transform || mode == DragMode.Pan)
                    ) {
                        mode = DragMode.Transform
                        zoom.transform(event.calculateCentroid(), event.calculatePan(), event.calculateZoom())
                        event.changes.forEach { it.consume() }
                        continue
                    }
                    val change = pressed.first()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val delta = change.positionChange()
                    when (mode) {
                        DragMode.Undecided -> {
                            if (change.isConsumed) {
                                mode = DragMode.Pager
                            } else {
                                accumulated += delta
                                if (accumulated.getDistance() > slop) {
                                    mode = when {
                                        zoom.isZoomed -> DragMode.Pan
                                        abs(accumulated.y) > abs(accumulated.x) -> DragMode.Vertical
                                        else -> DragMode.Pager
                                    }
                                    when (mode) {
                                        DragMode.Pan -> {
                                            zoom.pan(accumulated)
                                            change.consume()
                                        }
                                        DragMode.Vertical -> {
                                            onVerticalDrag(accumulated.y)
                                            change.consume()
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                        }
                        DragMode.Transform, DragMode.Pan -> {
                            if (zoom.isZoomed) zoom.pan(delta)
                            change.consume()
                        }
                        DragMode.Vertical -> {
                            onVerticalDrag(delta.y)
                            change.consume()
                        }
                        DragMode.Pager -> Unit
                    }
                }
                finished = true
                when (mode) {
                    DragMode.Vertical -> onVerticalDragEnd(tracker.calculateVelocity().y)
                    DragMode.Transform -> if (zoom.scale < 1.05f) scope.launch { zoom.reset() }
                    else -> Unit
                }
            } finally {
                // Gesture cut off (the page was recomposed with new keys, the viewer closed):
                // still let go of a vertical drag, or the photo stays half dragged.
                if (!finished && mode == DragMode.Vertical) onVerticalDragEnd(0f)
            }
        }
    }
