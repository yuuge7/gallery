package dev.yuuge7.gallery.ui.memories

import android.text.format.DateFormat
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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.OpenInFull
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.Memory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val SLIDE_MS = 5000

/**
 * Full-screen memory reel: auto-advances, tap sides to skip, hold to pause, swipe down to close,
 * swipe up (or the open button) to see the photo in the viewer. The reel waits under the viewer
 * while [held] and goes on from the same photo when it closes. [items] are the memory's photos still in
 * the library: one deleted in the viewer leaves the reel.
 *
 * Slide timing runs on raw frame times, not on Compose animations: those finish instantly when
 * the system animation scale is 0 (battery saver, "Remove animations", developer options), which
 * used to flash through the whole reel in a blink. A slide's clock starts once its photo is shown.
 */
@Composable
fun StoryScreen(memory: Memory, items: List<MediaItem>, held: Boolean, onOpen: (MediaItem) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var index by remember { mutableIntStateOf(0) }
    // Bumped on every slide change (including restarting the current one).
    var slide by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var progress by remember { mutableFloatStateOf(0f) }
    // The last slide whose photo finished loading (or failed to).
    var loaded by remember { mutableStateOf<Long?>(null) }
    // Bottom of the title and buttons: taps there belong to the buttons, not to skipping slides.
    var headerBottom by remember { mutableFloatStateOf(0f) }

    BackHandler(onBack = onClose)

    // The gesture handlers outlive a change of the list.
    val latest by rememberUpdatedState(items)
    var shownId by remember { mutableStateOf(items.firstOrNull()?.id) }

    fun show(i: Int) {
        when {
            i < 0 -> Unit
            i > latest.lastIndex -> onClose()
            else -> {
                index = i
                shownId = latest[i].id
                progress = 0f
                slide++
            }
        }
    }

    LaunchedEffect(items) {
        val at = items.indexOfFirst { it.id == shownId }
        when {
            items.isEmpty() -> onClose()
            at < 0 -> show(index.coerceAtMost(items.lastIndex))
            else -> index = at
        }
    }
    val current = items.getOrNull(index) ?: items.lastOrNull() ?: return

    val ready = loaded == current.id
    LaunchedEffect(slide, paused, ready, held) {
        if (paused || held || !ready) return@LaunchedEffect
        val from = progress
        var start = -1L
        var last = -1L
        while (progress < 1f) {
            withFrameNanos { now ->
                if (start < 0) start = now
                // No frames while the app is in the background: that gap doesn't count, or the slide
                // would be skipped the moment the story is back on screen.
                if (last >= 0 && now - last > MAX_FRAME_GAP_NS) start += now - last
                last = now
                progress = (from + (now - start) / 1_000_000f / SLIDE_MS).coerceAtMost(1f)
            }
        }
        show(index + 1)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Tapping the sides isn't reachable with TalkBack or switch access: same moves as actions.
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction("Next photo") { show(index + 1); true },
                    CustomAccessibilityAction("Previous photo") { show(index - 1); true },
                    CustomAccessibilityAction(if (paused) "Resume" else "Pause") { paused = !paused; true },
                )
            }
            .graphicsLayer {
                translationY = dragY
                val s = 1f - (dragY / size.height).coerceIn(0f, 0.3f)
                scaleX = s
                scaleY = s
            }
            .pointerInput(Unit) {
                var up = 0f
                detectVerticalDragGestures(
                    onDragStart = { up = 0f },
                    onDragEnd = {
                        when {
                            dragY > SWIPE.toPx() -> onClose()
                            up < -SWIPE.toPx() -> {
                                dragY = 0f
                                latest.getOrNull(index)?.let(onOpen)
                            }
                            else -> dragY = 0f
                        }
                    },
                    onDragCancel = { dragY = 0f },
                ) { change, amount ->
                    change.consume()
                    up = (up + amount).coerceAtMost(0f)
                    dragY = (dragY + amount).coerceAtLeast(0f)
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (down.position.y < headerBottom) return@awaitEachGesture
                    paused = true
                    val up = waitForUpOrCancellation()
                    paused = false
                    if (up != null && up.uptimeMillis - down.uptimeMillis < 250) {
                        when {
                            down.position.x >= size.width / 3 -> show(index + 1)
                            // Back restarts the current slide unless it just began.
                            progress > 0.15f || index == 0 -> show(index)
                            else -> show(index - 1)
                        }
                    }
                }
            }
    ) {
        AnimatedContent(
            targetState = current,
            contentKey = { it.id },
            transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(400)) },
            label = "story",
        ) { item ->
            // Slow push-in while the slide is up.
            val zoom = remember { Animatable(1f) }
            LaunchedEffect(Unit) { zoom.animateTo(1.05f, tween(SLIDE_MS + 800, easing = LinearEasing)) }
            val model = remember(item.uri) { ImageRequest.Builder(context).data(item.uri).build() }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Filling a tall screen with a wide photo would keep only its middle third, so
                // a photo shaped unlike the screen is shown whole over a blurred copy of itself.
                val sideways = item.orientation == 90 || item.orientation == 270
                val w = if (sideways) item.height else item.width
                val h = if (sideways) item.width else item.height
                val screen = maxWidth / maxHeight
                val fill = w <= 0 || h <= 0 || (w.toFloat() / h / screen) in 0.8f..1.25f
                if (!fill) {
                    AsyncImage(
                        model = model,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .blur(40.dp)
                            .drawWithContent {
                                drawContent()
                                drawRect(Color.Black.copy(alpha = 0.45f))
                            },
                    )
                }
                AsyncImage(
                    model = model,
                    contentDescription = item.displayName,
                    contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
                    // Only the slide on screen counts: a fading-out slide finishing late must not
                    // overwrite it, or the reel would wait forever.
                    onSuccess = { if (item.id == shownId) loaded = item.id },
                    onError = { if (item.id == shownId) loaded = item.id },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoom.value
                            scaleY = zoom.value
                        },
                )
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.25f to Color.Transparent))
        )
        Column(
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { headerBottom = it.size.height.toFloat() }
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items.indices.forEach { i ->
                    LinearProgressIndicator(
                        progress = {
                            when {
                                i < index -> 1f
                                i == index -> progress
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
                    val locale = LocalConfiguration.current.locales[0]
                    Text(
                        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMdyyyy"), locale)
                            .format(Instant.ofEpochMilli(current.dateTaken).atZone(ZoneId.systemDefault())),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                IconButton(onClick = { onOpen(current) }) {
                    Icon(Icons.Filled.OpenInFull, "Open photo", tint = Color.White)
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
            }
        }
    }
}

/** How far a swipe goes to close the reel or open the photo. */
private val SWIPE = 72.dp

/** A longer pause between two frames means the story was off screen. */
private const val MAX_FRAME_GAP_NS = 250_000_000L
