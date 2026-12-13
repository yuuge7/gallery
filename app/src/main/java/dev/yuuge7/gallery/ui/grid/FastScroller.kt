package dev.yuuge7.gallery.ui.grid

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Draggable thumb on the right edge that appears while scrolling a long grid,
 * with a date bubble while it is held.
 */
@Composable
fun BoxScope.FastScroller(
    state: LazyGridState,
    labelAt: (index: Int) -> String?,
    topPadding: androidx.compose.ui.unit.Dp = 0.dp,
    bottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val total by remember { derivedStateOf { state.layoutInfo.totalItemsCount } }
    val visibleCount by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.size } }
    if (total < 80 || visibleCount == 0) return

    var dragging by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val scrolling = state.isScrollInProgress
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) shown = true
        else {
            delay(1500)
            shown = false
        }
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thumbHeight = 48.dp
    var dragY by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(
        Modifier
            .align(Alignment.TopEnd)
            .fillMaxHeight()
            .padding(top = topPadding, bottom = bottomPadding)
            .width(160.dp)
    ) {
        val track = with(density) { (maxHeight - thumbHeight).toPx() }.coerceAtLeast(1f)
        val scrollFraction by remember {
            derivedStateOf {
                val max = (state.layoutInfo.totalItemsCount - state.layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
                (state.firstVisibleItemIndex.toFloat() / max).coerceIn(0f, 1f)
            }
        }
        val y = if (dragging) dragY else scrollFraction * track

        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.offset { IntOffset(0, y.roundToInt()) },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(112.dp), contentAlignment = Alignment.CenterEnd) {
                    if (dragging) {
                        val label by remember(labelAt) { derivedStateOf { labelAt(state.firstVisibleItemIndex) } }
                        label?.let { text ->
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shadowElevation = 2.dp,
                            ) {
                                Text(
                                    text,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shadowElevation = 3.dp,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(width = 40.dp, height = thumbHeight)
                        .pointerInput(track) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    dragY = scrollFraction * track
                                    dragging = true
                                },
                                onDragEnd = { dragging = false },
                                onDragCancel = { dragging = false },
                            ) { change, amount ->
                                change.consume()
                                dragY = (dragY + amount).coerceIn(0f, track)
                                // Same scale the thumb is drawn with (scrollFraction), so it doesn't
                                // jump when the finger lifts.
                                val count = state.layoutInfo.totalItemsCount
                                val max = (count - state.layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
                                val target = if (dragY >= track) {
                                    count - 1 // the very end, past a last row only partly on screen
                                } else {
                                    ((dragY / track) * max).roundToInt()
                                }.coerceIn(0, (count - 1).coerceAtLeast(0))
                                scope.launch { state.scrollToItem(target) }
                            }
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.UnfoldMore, contentDescription = "Scroll", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}
