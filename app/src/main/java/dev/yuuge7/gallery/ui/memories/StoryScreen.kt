package dev.yuuge7.gallery.ui.memories

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.yuuge7.gallery.data.Memory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val SLIDE_MS = 5000

/** Full-screen memory reel: auto-advances, tap sides to skip, hold to pause, swipe down to close. */
@Composable
fun StoryScreen(memory: Memory, onClose: () -> Unit) {
    val context = LocalContext.current
    var index by remember { mutableIntStateOf(0) }
    // Bumped on every slide change (including restarting the current one).
    var slide by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val progress = remember { Animatable(0f) }
    val reset = remember { booleanArrayOf(false) }

    BackHandler(onBack = onClose)

    fun show(i: Int) {
        when {
            i < 0 -> Unit
            i > memory.items.lastIndex -> onClose()
            else -> {
                index = i
                reset[0] = true
                slide++
            }
        }
    }

    LaunchedEffect(slide, paused) {
        if (reset[0]) {
            reset[0] = false
            progress.snapTo(0f)
        }
        if (paused) return@LaunchedEffect
        val remaining = ((1f - progress.value) * SLIDE_MS).toInt().coerceAtLeast(1)
        progress.animateTo(1f, tween(remaining, easing = LinearEasing))
        show(index + 1)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .graphicsLayer {
                translationY = dragY
                val s = 1f - (dragY / size.height).coerceIn(0f, 0.3f)
                scaleX = s
                scaleY = s
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = { if (dragY > 200f) onClose() else dragY = 0f },
                    onDragCancel = { dragY = 0f },
                ) { change, amount ->
                    change.consume()
                    dragY = (dragY + amount).coerceAtLeast(0f)
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    paused = true
                    val up = waitForUpOrCancellation()
                    paused = false
                    if (up != null && up.uptimeMillis - down.uptimeMillis < 250) {
                        when {
                            down.position.x >= size.width / 3 -> show(index + 1)
                            // Back restarts the current slide unless it just began.
                            progress.value > 0.15f || index == 0 -> show(index)
                            else -> show(index - 1)
                        }
                    }
                }
            }
    ) {
        AnimatedContent(
            targetState = index,
            transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(400)) },
            label = "story",
        ) { i ->
            val item = memory.items[i]
            // Slow push-in while the slide is up.
            val zoom = remember(i) { Animatable(1f) }
            LaunchedEffect(i) { zoom.animateTo(1.08f, tween(SLIDE_MS + 800, easing = LinearEasing)) }
            AsyncImage(
                model = remember(item.uri) { ImageRequest.Builder(context).data(item.uri).build() },
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom.value
                        scaleY = zoom.value
                    },
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.25f to Color.Transparent))
        )
        Column(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                memory.items.indices.forEach { i ->
                    LinearProgressIndicator(
                        progress = {
                            when {
                                i < index -> 1f
                                i == index -> progress.value
                                else -> 0f
                            }
                        },
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.35f),
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(memory.title, color = Color.White, style = MaterialTheme.typography.titleLarge)
                    val item = memory.items[index]
                    Text(
                        DateTimeFormatter.ofPattern("MMM d, yyyy", LocalConfiguration.current.locales[0])
                            .format(Instant.ofEpochMilli(item.dateTaken).atZone(ZoneId.systemDefault())),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
            }
        }
    }
}
