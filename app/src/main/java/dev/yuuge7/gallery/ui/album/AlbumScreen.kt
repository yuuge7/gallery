package dev.yuuge7.gallery.ui.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.ViewerMode
import dev.yuuge7.gallery.ui.common.BarAction
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.common.LibrarySelectionBar
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.SelectionBottomBar
import dev.yuuge7.gallery.ui.common.SelectionTopBar
import dev.yuuge7.gallery.ui.grid.Grouping
import dev.yuuge7.gallery.ui.grid.MediaGrid
import kotlinx.coroutines.launch

/** A device folder or a smart collection (Favorites, Videos, Recently added). */
@Composable
fun AlbumScreen(source: MediaSource) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val flow = remember(source) { container.media.observe(source) }
    val items by flow.collectAsStateWithLifecycle(initialValue = null)
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // The same zoom level as Photos: pinching here changes it there too, and it is kept.
    val level = settings.gridLevel
    var selection by remember(source) { mutableStateOf(emptySet<Long>()) }
    var menu by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val list = items

    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }

    val grouping = when (source) {
        is MediaSource.Folder, MediaSource.RecentlyAdded -> Grouping.None
        else -> level.grouping
    }

    Scaffold(
        topBar = {
            if (selection.isEmpty()) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { appState.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    },
                    title = {
                        Column {
                            Text(source.title)
                            if (list != null) {
                                Text(
                                    if (list.size == 1) "1 item" else "${list.size} items",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        if (source is MediaSource.Folder) {
                            val hidden = source.bucketId in settings.hiddenBuckets
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More options") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Show in Photos") },
                                        trailingIcon = { Checkbox(checked = !hidden, onCheckedChange = null) },
                                        onClick = {
                                            menu = false
                                            scope.launch { container.settings.setBucketHidden(source.bucketId, !hidden) }
                                        },
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            } else {
                SelectionTopBar(selection.size, onClear = { selection = emptySet() })
            }
        },
        bottomBar = {
            if (selection.isNotEmpty()) {
                LibrarySelectionBar(list.orEmpty().filter { it.id in selection }) { selection = emptySet() }
            }
        },
    ) { padding ->
        when {
            list == null -> Loading(Modifier.padding(padding))
            list.isEmpty() -> EmptyMessage("Nothing here yet", Modifier.padding(padding))
            else -> MediaGrid(
                items = list,
                columns = level.columns,
                grouping = grouping,
                state = gridState,
                selection = selection,
                onSelectionChange = { selection = it },
                onOpen = { appState.openViewer(flow, list, it) },
                onZoom = { zoomIn ->
                    val next = if (zoomIn) level.zoomIn() else level.zoomOut()
                    if (next != level) scope.launch { container.settings.setGridLevel(next) }
                },
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 8.dp),
            )
        }
    }
}

@Composable
fun TrashScreen() {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val items by container.media.trash.collectAsStateWithLifecycle()
    var selection by remember { mutableStateOf(emptySet<Long>()) }
    var confirm by remember { mutableStateOf<List<MediaItem>?>(null) }
    var menu by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val list = items
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (selection.isEmpty()) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { appState.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    },
                    title = { Text("Trash") },
                    actions = {
                        if (!list.isNullOrEmpty()) {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More options") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("Empty trash") }, onClick = {
                                        menu = false
                                        confirm = list
                                    })
                                    DropdownMenuItem(text = { Text("Restore all") }, onClick = {
                                        menu = false
                                        actions.restore(list)
                                    })
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            } else {
                SelectionTopBar(selection.size, onClear = { selection = emptySet() })
            }
        },
        bottomBar = {
            if (selection.isNotEmpty()) {
                val selected = list.orEmpty().filter { it.id in selection }
                SelectionBottomBar(
                    listOf(
                        BarAction(Icons.Outlined.RestoreFromTrash, "Restore") { actions.restore(selected) { selection = emptySet() } },
                        BarAction(Icons.Outlined.DeleteForever, "Delete") { confirm = selected },
                    )
                )
            }
        },
    ) { padding ->
        when {
            list == null -> Loading(Modifier.padding(padding))
            list.isEmpty() -> EmptyMessage("No items in trash", Modifier.padding(padding))
            else -> MediaGrid(
                items = list,
                columns = 3,
                grouping = Grouping.None,
                state = gridState,
                selection = selection,
                onSelectionChange = { selection = it },
                onOpen = { appState.openViewer(container.media.trash, list, it, ViewerMode.Trash) },
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 8.dp),
                leadingCount = 1,
                leading = {
                    item(key = "info", span = { GridItemSpan(maxLineSpan) }) {
                        androidx.compose.foundation.layout.Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "Items in trash are permanently deleted after 30 days.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        }
    }

    confirm?.let { toDelete ->
        ConfirmDialog(
            title = if (toDelete.size == 1) "Delete permanently?" else "Delete ${toDelete.size} items permanently?",
            text = "These items will be deleted from your device. This can't be undone.",
            confirm = "Delete",
            onDismiss = { confirm = null },
            onConfirm = {
                confirm = null
                actions.deleteForever(toDelete) { selection = emptySet() }
            },
        )
    }
}

@Composable
private fun Loading(modifier: Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun EmptyMessage(text: String, modifier: Modifier) {
    Column(
        modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.PhotoLibrary, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
