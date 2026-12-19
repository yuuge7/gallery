package dev.yuuge7.gallery.ui.grid

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toSize
import coil3.compose.AsyncImage
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.thumb
import dev.yuuge7.gallery.data.THUMB_PX
import dev.yuuge7.gallery.data.formatDuration
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.common.rememberToday
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

/**
 * Builds the header/media entry list off the main thread, keeping the previous one until ready.
 * A small list is built right away, so the grid shows on its first frame instead of after a gap.
 */
@Composable
fun rememberTimeline(items: List<MediaItem>, grouping: Grouping, locale: Locale): Pair<Grouping, Timeline>? {
    val today = rememberToday()
    val patterns = remember(locale) { DatePatterns.best(locale) }
    fun build() = BuiltTimeline(grouping, locale, today, TimelineBuilder.build(items, grouping, today, locale = locale, patterns = patterns))
    var built by remember { mutableStateOf(if (items.size <= SYNC_BUILD_MAX) build() else null) }
    LaunchedEffect(items, grouping, locale, today) {
        val current = built
        // Already built for exactly this (the synchronous first build): nothing to redo.
        if (current != null && current.grouping == grouping && current.locale == locale && current.today == today && current.timeline.items === items) {
            return@LaunchedEffect
        }
        built = withContext(Dispatchers.Default) { build() }
    }
    return built?.let { it.grouping to it.timeline }
}

private class BuiltTimeline(val grouping: Grouping, val locale: Locale, val today: LocalDate, val timeline: Timeline)

/** Lists up to this size are grouped on the main thread: it takes well under a frame. */
private const val SYNC_BUILD_MAX = 2_000

/**
 * The photo grid used everywhere: date headers, pinch to change density, long-press and
 * drag to select a range, tap to open, fast scroller.
 */
@Composable
fun MediaGrid(
    items: List<MediaItem>,
    /** Columns on a phone held upright; see [columnsFor]. */
    columns: Int,
    grouping: Grouping,
    state: LazyGridState,
    selection: Set<Long>,
    onSelectionChange: (Set<Long>) -> Unit,
    onOpen: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    onZoom: ((zoomIn: Boolean) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
    leadingCount: Int = 0,
    leading: LazyGridScope.() -> Unit = {},
    /** Scroll to this item's date header once, then call [onRevealed]. */
    revealId: Long? = null,
    onRevealed: () -> Unit = {},
    /** Briefly mark this item's cell, then call [onFlashed]. */
    flashId: Long? = null,
    onFlashed: () -> Unit = {},
) {
    val locale = LocalConfiguration.current.locales[0]
    val scrollPattern = remember(locale) { DatePatterns.best(locale).scroll }
    val built = rememberTimeline(items, grouping, locale)
    if (built == null) {
        // A big library is still being grouped by date: say so instead of showing an empty page.
        Box(
            modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator() }
        return
    }
    val (builtGrouping, timeline) = built
    // The column count is meant for a phone held upright; wider windows get more, same-sized cells.
    val widthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val gridColumns = columnsFor(columns, widthDp)
    val showDuration = widthDp / gridColumns >= MIN_DURATION_CELL_DP * LocalDensity.current.fontScale
    val appState = LocalAppState.current
    val selectionMode = selection.isNotEmpty()
    val thumbPx = THUMB_PX
    val currentSelection by rememberUpdatedState(selection)
    val currentOnChange by rememberUpdatedState(onSelectionChange)
    val currentOnZoom by rememberUpdatedState(onZoom)
    val currentOnRevealed by rememberUpdatedState(onRevealed)
    val haptics = LocalHapticFeedback.current
    var autoScroll by remember { mutableFloatStateOf(0f) }
    // Extends a drag selection to what is under the finger now; set while one runs, so cells that
    // auto-scroll moves under a finger held still get selected too.
    val extendDrag = remember { arrayOfNulls<() -> Unit>(1) }
    // True while a long-press drag selection runs; its finger-up must not also click the cell.
    val dragSelecting = remember { booleanArrayOf(false) }
    // The grid's own scrolling sees moves before the outer drag detector, so it is paused meanwhile.
    var scrollPaused by remember { mutableStateOf(false) }
    var zoomAnchor by remember { mutableStateOf<Long?>(null) }

    // Drop selected items that left the list (deleted or moved elsewhere), so counts and actions match.
    LaunchedEffect(items) {
        val selected = currentSelection
        if (selected.isEmpty()) return@LaunchedEffect
        val present = items.mapTo(HashSet(items.size)) { it.id }
        if (selected.any { it !in present }) currentOnChange(selected.filterTo(HashSet()) { it in present })
    }

    LaunchedEffect(autoScroll) {
        if (autoScroll == 0f) return@LaunchedEffect
        while (isActive) {
            state.scrollBy(autoScroll)
            extendDrag[0]?.invoke()
            delay(16)
        }
    }

    // Keep the same photo at the top after a pinch changes density.
    // The new timeline can arrive a frame after the column change; wait for it.
    LaunchedEffect(timeline, gridColumns) {
        val anchor = zoomAnchor ?: return@LaunchedEffect
        if (builtGrouping != grouping) return@LaunchedEffect
        val idx = timeline.mediaIndexOf(anchor)
        if (idx >= 0) state.scrollToItem(leadingCount + timeline.entryIndexOf(idx))
        zoomAnchor = null
    }

    // "Show in Photos": put the item's date header at the top, or, deep in a long day or month,
    // the row above the item. Waits for the timeline of the current grouping.
    LaunchedEffect(revealId, timeline) {
        val id = revealId ?: return@LaunchedEffect
        if (builtGrouping != grouping) return@LaunchedEffect
        val idx = timeline.mediaIndexOf(id)
        if (idx >= 0) {
            val target = timeline.revealEntryOf(idx, gridColumns)
            // The first header sits under the leading rows (memories): show those too.
            state.scrollToItem(if (target == 0) 0 else leadingCount + target)
            // Let the grid lay out at the new place before others read its layout info.
            withFrameNanos { }
        }
        currentOnRevealed()
    }

    // While the viewer is open, keep the photo it shows in view so closing lands on it.
    val viewerId = appState.viewerCurrentId
    LaunchedEffect(viewerId, timeline, revealId) {
        val id = viewerId ?: return@LaunchedEffect
        if (revealId != null) return@LaunchedEffect
        val idx = timeline.mediaIndexOf(id)
        if (idx < 0) return@LaunchedEffect
        val lazyIndex = leadingCount + timeline.entryIndexOf(idx)
        val visible = state.layoutInfo.visibleItemsInfo
        val fullyVisible = visible.any { it.index == lazyIndex && it.offset.y >= 0 && it.offset.y + it.size.height <= state.layoutInfo.viewportEndOffset - state.layoutInfo.afterContentPadding }
        if (!fullyVisible) state.scrollToItem((lazyIndex - gridColumns * 2).coerceAtLeast(0))
    }

    fun mediaIndexAt(position: Offset): Int? {
        // Item offsets start after the top content padding (viewportStartOffset is minus that padding),
        // while pointer positions start at the top of the grid.
        val info = state.layoutInfo
        val p = position.round() + IntOffset(0, info.viewportStartOffset)
        val hit = info.visibleItemsInfo.firstOrNull {
            IntRect(it.offset, it.size).contains(p)
        } ?: return null
        val id = hit.key as? Long ?: return null
        return timeline.mediaIndexOf(id).takeIf { it >= 0 }
    }

    fun rangeIds(a: Int, b: Int): List<Long> =
        timeline.items.subList(minOf(a, b), maxOf(a, b) + 1).map { it.id }

    val density = LocalDensity.current
    val edge = with(density) { 96.dp.toPx() }

    Box(modifier) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridColumns),
            state = state,
            userScrollEnabled = !scrollPaused,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // Two-finger pinch: consumed in the Initial pass so the grid does not scroll.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var zoom = 1f
                        var fired = false
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (dragSelecting[0]) {
                                event.changes.forEach { if (it.changedToUpIgnoreConsumed()) it.consume() }
                            }
                            if (event.changes.count { it.pressed } >= 2 && currentOnZoom != null) {
                                zoom *= event.calculateZoom()
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                if (!fired && (zoom > 1.25f || zoom < 0.8f)) {
                                    fired = true
                                    zoomAnchor = state.layoutInfo.visibleItemsInfo
                                        .firstNotNullOfOrNull { it.key as? Long }
                                    currentOnZoom?.invoke(zoom > 1f)
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        // All fingers up: a drag selection that was cut short (list changed) is over too.
                        dragSelecting[0] = false
                    }
                }
                .pointerInput(timeline) {
                    var anchor = -1
                    var last = -1
                    var base = emptySet<Long>()
                    var adding = true
                    var finger = Offset.Zero
                    fun extend() {
                        if (anchor < 0) return
                        // Past the last (or before the first) cell on screen, e.g. over the bottom
                        // bar while auto-scrolling: the nearest cell on screen.
                        val idx = mediaIndexAt(finger) ?: run {
                            val visible = state.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long }
                            val id = when {
                                finger.y > size.height - edge -> visible.lastOrNull()
                                finger.y < edge -> visible.firstOrNull()
                                else -> null
                            } ?: return
                            timeline.mediaIndexOf(id).takeIf { it >= 0 }
                        } ?: return
                        if (idx != last) {
                            last = idx
                            val ids = rangeIds(anchor, idx)
                            currentOnChange(if (adding) base + ids else base - ids)
                        }
                    }
                    try {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset ->
                                val idx = mediaIndexAt(offset) ?: return@detectDragGesturesAfterLongPress
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                dragSelecting[0] = true
                                scrollPaused = true
                                anchor = idx
                                last = idx
                                base = currentSelection
                                adding = timeline.items[idx].id !in base
                                currentOnChange(if (adding) base + timeline.items[idx].id else base - timeline.items[idx].id)
                                extendDrag[0] = ::extend
                            },
                            onDragEnd = {
                                extendDrag[0] = null
                                dragSelecting[0] = false
                                scrollPaused = false
                                anchor = -1
                                autoScroll = 0f
                            },
                            onDragCancel = {
                                extendDrag[0] = null
                                dragSelecting[0] = false
                                scrollPaused = false
                                anchor = -1
                                autoScroll = 0f
                            },
                            onDrag = { change, _ ->
                                if (anchor < 0) return@detectDragGesturesAfterLongPress
                                finger = change.position
                                extend()
                                val y = change.position.y
                                val h = size.height
                                autoScroll = when {
                                    y > h - edge -> ((y - (h - edge)) / edge) * 24f
                                    y < edge -> -((edge - y) / edge) * 24f
                                    else -> 0f
                                }
                            },
                        )
                    } finally {
                        // Restarted for a new list mid-drag: this drag's range no longer applies, and
                        // the detector calls neither onDragEnd nor onDragCancel when it is cancelled,
                        // so the grid would stay unscrollable (and auto-scrolling) with no finger down.
                        // dragSelecting stays until that finger lifts (cleared below), so the lift
                        // isn't taken as a tap on the cell under it.
                        extendDrag[0] = null
                        scrollPaused = false
                        autoScroll = 0f
                    }
                },
        ) {
            leading()
            items(
                count = timeline.entries.size,
                key = { timeline.entries[it].key },
                span = { if (timeline.entries[it] is HeaderEntry) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { if (timeline.entries[it] is HeaderEntry) 0 else 1 },
            ) { i ->
                when (val entry = timeline.entries[i]) {
                    is HeaderEntry -> {
                        val ids = remember(entry, timeline) { timeline.items.subList(entry.start, entry.end).map { it.id } }
                        val allSelected = selectionMode && ids.all { it in selection }
                        DateHeader(
                            title = entry.title,
                            large = grouping == Grouping.Month,
                            selectionMode = selectionMode,
                            selected = allSelected,
                            onToggle = {
                                onSelectionChange(if (allSelected) selection - ids.toSet() else selection + ids)
                            },
                        )
                    }
                    is MediaEntry -> {
                        val item = entry.item
                        val selected = item.id in selection
                        val toggle = { onSelectionChange(if (selected) selection - item.id else selection + item.id) }
                        MediaCell(
                            item = item,
                            thumbPx = thumbPx,
                            showDuration = showDuration,
                            selectionMode = selectionMode,
                            selected = selected,
                            hidden = viewerId == item.id,
                            flash = flashId == item.id,
                            onFlashed = onFlashed,
                            onClick = { if (selectionMode) toggle() else onOpen(item) },
                            onToggle = toggle,
                        )
                    }
                }
            }
        }
        FastScroller(
            state = state,
            labelAt = { index ->
                val entry = timeline.entries.getOrNull(index - leadingCount)
                val item = when (entry) {
                    is MediaEntry -> entry.item
                    is HeaderEntry -> timeline.items.getOrNull(entry.start)
                    null -> timeline.items.firstOrNull()
                }
                item?.let { scrollLabelFor(it, scrollPattern, locale = locale) }
            },
            topPadding = contentPadding.calculateTopPadding(),
            bottomPadding = contentPadding.calculateBottomPadding(),
        )
    }
}

@Composable
private fun DateHeader(
    title: String,
    large: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (selectionMode) Modifier.toggleable(selected, role = Role.Checkbox) { onToggle() } else Modifier)
            .semantics { heading() }
            .padding(start = 16.dp, end = 16.dp, top = if (large) 24.dp else 20.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            title,
            style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Narrowest cell a video's length fits in, at the default font size. */
private const val MIN_DURATION_CELL_DP = 60f

/** Behind white marks on a photo, so they also show on a white one. */
val OnPhotoScrim = Color.Black.copy(alpha = 0.55f)

private class BoundsHolder {
    var rect: Rect? = null
}

@Composable
fun MediaCell(
    item: MediaItem,
    thumbPx: Int,
    /** False where the cell is too narrow for a video's length next to the play icon. */
    showDuration: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    hidden: Boolean,
    onClick: () -> Unit,
    /** Selects or deselects: what a long press does, for TalkBack and, with the space bar, keyboards. */
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    flash: Boolean = false,
    onFlashed: () -> Unit = {},
) {
    val bounds = LocalAppState.current.thumbBounds
    val holder = remember(item.id) { BoundsHolder() }
    DisposableEffect(item.id) {
        onDispose { bounds.remove(item.id, holder.rect) }
    }
    val inset by animateDpAsState(if (selected) 12.dp else 0.dp, label = "inset")
    val corner by animateDpAsState(if (selected) 12.dp else 0.dp, label = "corner")
    // A damaged file has no thumbnail: mark it instead of leaving an empty tile.
    var broken by remember(item.id, item.dateModified) { mutableStateOf(false) }
    Box(
        modifier
            .aspectRatio(1f)
            .onGloballyPositioned { coords ->
                val rect = Rect(coords.positionInWindow(), coords.size.toSize())
                holder.rect = rect
                bounds[item.id] = rect
            }
            .onPreviewKeyEvent { event ->
                if (event.key != Key.Spacebar) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyUp) onToggle()
                true
            }
            .clickable(onClick = onClick)
            .semantics {
                if (selectionMode) {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(selected)
                } else {
                    onLongClick("Select") { onToggle(); true }
                }
            }
            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
    ) {
        AsyncImage(
            model = item.thumb(thumbPx),
            contentDescription = item.displayName,
            contentScale = ContentScale.Crop,
            onError = { broken = true },
            onSuccess = { broken = false },
            modifier = Modifier
                .fillMaxSize()
                .padding(inset)
                .clip(RoundedCornerShape(corner))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .graphicsLayer { alpha = if (hidden) 0f else 1f },
        )
        if (!hidden) {
            if (broken) {
                Icon(
                    Icons.Outlined.BrokenImage,
                    contentDescription = "Can't show this file",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(32.dp),
                )
            }
            if (item.isVideo) {
                Row(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp + inset, end = 4.dp + inset)
                        .background(OnPhotoScrim, CircleShape)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showDuration) {
                        Text(
                            formatDuration(item.durationMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(start = 4.dp, end = 2.dp),
                        )
                    }
                    Icon(Icons.Filled.PlayCircle, "Video", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
            if (item.isFavorite && !selectionMode) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = "Favorite",
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .background(OnPhotoScrim, CircleShape)
                        .padding(2.dp)
                        .size(16.dp),
                )
            }
            if (selectionMode) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(22.dp)
                        .background(if (selected) MaterialTheme.colorScheme.onPrimary else OnPhotoScrim, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                        contentDescription = null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (flash) FlashOverlay(onFlashed)
        }
    }
}

/** Two quick pulses around a cell, so the eye finds the photo "Show in Photos" landed on. */
@Composable
private fun BoxScope.FlashOverlay(onDone: () -> Unit) {
    val alpha = remember { Animatable(0f) }
    val color = MaterialTheme.colorScheme.primary
    val currentOnDone by rememberUpdatedState(onDone)
    LaunchedEffect(Unit) {
        repeat(2) {
            alpha.animateTo(1f, tween(200))
            alpha.animateTo(0f, tween(450))
        }
        currentOnDone()
    }
    Box(
        Modifier
            .matchParentSize()
            .drawBehind {
                val a = alpha.value
                drawRect(color.copy(alpha = 0.25f * a))
                val w = 3.dp.toPx()
                drawRect(color.copy(alpha = a), topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), style = Stroke(w))
            }
    )
}
