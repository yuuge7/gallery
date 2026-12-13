package dev.yuuge7.gallery.ui.photos

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.Memories
import dev.yuuge7.gallery.data.Memory
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.common.PruneSelection
import dev.yuuge7.gallery.ui.common.LibrarySelectionBar
import dev.yuuge7.gallery.ui.common.SelectionTopBar
import dev.yuuge7.gallery.ui.common.Thumbnail
import dev.yuuge7.gallery.ui.grid.MediaGrid
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.material3.Button
import androidx.compose.ui.text.style.TextAlign
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.openAppSettings
import androidx.compose.ui.platform.LocalContext

@Composable
fun PhotosScreen(partialAccess: Boolean, onManageAccess: () -> Unit, navBar: @Composable () -> Unit) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val items by container.timeline.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val selection = appState.photosSelection
    val list = items
    // Here too, not only in the grid: when the last photos go, the grid (and its pruning) is gone.
    PruneSelection(list, selection) { appState.photosSelection = it }

    // Built off the main thread: it walks the whole library on every change.
    val today = rememberToday()
    val memories by produceState(emptyList<Memory>(), list, settings.showMemories, today) {
        value = if (list == null || !settings.showMemories) emptyList()
        else withContext(Dispatchers.Default) { Memories.build(list, today) }
    }

    // Memories are built after the grid first shows. The grid keeps its first item ("Today")
    // pinned when the row is inserted above it, which left the row hidden off the top until the
    // user happened to scroll up. If the grid was at the very top, reveal the row. (Below the
    // partial-access banner the row is inserted under the pinned banner, so it shows anyway.)
    val hasMemories = memories.isNotEmpty()
    LaunchedEffect(hasMemories) {
        val grid = appState.photosGrid
        if (hasMemories && !partialAccess && grid.firstVisibleItemIndex == 1 && grid.firstVisibleItemScrollOffset == 0) {
            grid.scrollToItem(0)
        }
    }

    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            if (selection.isEmpty()) {
                TopAppBar(
                    title = {
                        Text("Gallery", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium))
                    },
                    actions = {
                        IconButton(onClick = { appState.push(Route.Settings) }) {
                            Icon(Icons.Outlined.Settings, "Settings")
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            } else {
                SelectionTopBar(selection.size, onClear = { appState.photosSelection = emptySet() })
            }
        },
        bottomBar = {
            if (selection.isEmpty()) navBar()
            else LibrarySelectionBar(
                selected = list.orEmpty().filter { it.id in selection },
                onDone = { appState.photosSelection = emptySet() },
            )
        },
    ) { padding ->
        when {
            list == null -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding), contentAlignment = Alignment.Center
            ) { CircularProgressIndicator() }

            list.isEmpty() -> {
                val library by container.media.media.collectAsStateWithLifecycle()
                EmptyState(
                    partialAccess = partialAccess,
                    onManageAccess = onManageAccess,
                    // Everything is in folders kept out of Photos: say so, instead of "No photos yet".
                    allHidden = !library.isNullOrEmpty(),
                    onOpenSettings = { appState.push(Route.Settings) },
                    modifier = Modifier.padding(padding),
                )
            }

            else -> {
                val leadingCount = (if (partialAccess) 1 else 0) + (if (memories.isNotEmpty()) 1 else 0)
                MediaGrid(
                    items = list,
                    columns = settings.gridLevel.columns,
                    grouping = settings.gridLevel.grouping,
                    state = appState.photosGrid,
                    selection = selection,
                    onSelectionChange = { appState.photosSelection = it },
                    onOpen = { item -> appState.openViewer(container.timeline, list, item) },
                    onZoom = { zoomIn ->
                        val next = if (zoomIn) settings.gridLevel.zoomIn() else settings.gridLevel.zoomOut()
                        scope.launch { container.settings.setGridLevel(next) }
                    },
                    contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 8.dp),
                    leadingCount = leadingCount,
                    revealId = appState.photosRevealId,
                    onRevealed = {
                        // Not in Photos after all (folder hidden meanwhile): nothing to mark.
                        val id = appState.photosRevealId
                        if (id != null && list.none { it.id == id }) appState.photosFlashId = null
                        appState.photosRevealId = null
                    },
                    flashId = appState.photosFlashId,
                    onFlashed = { appState.photosFlashId = null },
                    leading = {
                        if (partialAccess) {
                            item(key = "partial", span = { GridItemSpan(maxLineSpan) }) {
                                PartialAccessBanner(onSelectMore = onManageAccess, onAllowAll = { openAppSettings(context) })
                            }
                        }
                        if (memories.isNotEmpty()) {
                            item(key = "memories", span = { GridItemSpan(maxLineSpan) }) {
                                MemoriesRow(memories) { appState.story = it }
                            }
                        }
                    },
                )
            }
        }
        // The top bar scrolls away entirely; keep the status bar readable over the photos.
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
        )
    }
}

@Composable
private fun MemoriesRow(memories: List<Memory>, onOpen: (Memory) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(memories, key = { it.key }) { memory ->
            Box(
                Modifier
                    .size(width = 112.dp, height = 168.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onOpen(memory) }
            ) {
                Thumbnail(memory.cover, Modifier.fillMaxSize())
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.5f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.65f),
                            )
                        )
                )
                Text(
                    memory.title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun PartialAccessBanner(onSelectMore: () -> Unit, onAllowAll: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Gallery can only see the photos you picked.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            // Asking again only offers the picker; full access is switched on in app settings.
            TextButton(onClick = onSelectMore) { Text("Select more") }
            TextButton(onClick = onAllowAll) { Text("Allow all") }
        }
    }
}

@Composable
private fun EmptyState(
    partialAccess: Boolean,
    onManageAccess: () -> Unit,
    allHidden: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.PhotoLibrary,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(16.dp))
        val (title, text) = when {
            allHidden -> "All folders are hidden" to "Every device folder is kept out of Photos. Choose which ones to show in Settings."
            partialAccess -> "No photos selected" to "Gallery can only see the photos and videos you chose. Allow access to all of them, or select more."
            else -> "No photos yet" to "Photos and videos you take or save will show up here."
        }
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        when {
            allHidden -> {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onOpenSettings) { Text("Open settings") }
            }
            partialAccess -> {
                val context = LocalContext.current
                Spacer(Modifier.height(16.dp))
                Button(onClick = onManageAccess) { Text("Select photos") }
                TextButton(onClick = { openAppSettings(context) }) { Text("Allow all in settings") }
            }
        }
    }
}

/** Today's date, updated when the day changes (Memories are "on this day"). */
@Composable
private fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            val now = LocalDateTime.now()
            val nextDay = now.toLocalDate().plusDays(1).atStartOfDay()
            delay(Duration.between(now, nextDay).toMillis() + 1_000)
            today = LocalDate.now()
        }
    }
    // Also catch up after the app was in the background across midnight.
    LifecycleResumeEffect(Unit) {
        val now = LocalDate.now()
        if (now != today) today = now
        onPauseOrDispose { }
    }
    return today
}
