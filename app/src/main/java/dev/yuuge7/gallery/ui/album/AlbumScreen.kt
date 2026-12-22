package dev.yuuge7.gallery.ui.album

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.yuuge7.gallery.data.AlbumSort
import dev.yuuge7.gallery.data.KindFilter
import dev.yuuge7.gallery.data.sortedFor
import dev.yuuge7.gallery.ui.albums.albumNameError
import dev.yuuge7.gallery.ui.albums.changeAlbums
import dev.yuuge7.gallery.ui.common.PruneSelection
import dev.yuuge7.gallery.ui.common.rememberSelection
import dev.yuuge7.gallery.ui.common.TextInputDialog
import kotlinx.coroutines.flow.map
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

/** A device folder, a smart collection (Favorites, Videos, Recently added), a user album or a place. */
@Composable
fun AlbumScreen(source: MediaSource) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val sort = if (source == MediaSource.RecentlyAdded) AlbumSort.Newest else settings.albumSort
    // Everything in Videos is a video: the filter chosen in an album would only empty it.
    val filter = if (source == MediaSource.Videos) KindFilter.All else settings.albumFilter
    // Sorted and filtered here, so the viewer pages through the same order the grid shows.
    val flow = remember(source, sort, filter) { container.observe(source).map { it?.sortedFor(sort, filter) } }
    val items by flow.collectAsStateWithLifecycle(initialValue = null)
    // The same zoom level as Photos: pinching here changes it there too, and it is kept.
    val level = settings.gridLevel
    var selection by rememberSelection(source)
    var menu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val list = items
    // A user album's name can change while it is open.
    val userAlbums by container.library.albums.collectAsStateWithLifecycle()
    val title = (source as? MediaSource.UserAlbum)?.let { s -> userAlbums.firstOrNull { it.id == s.albumId }?.name } ?: source.title

    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }
    PruneSelection(list, selection) { selection = it }

    val grouping = when {
        sort == AlbumSort.Name || sort == AlbumSort.Largest -> Grouping.None
        source is MediaSource.Folder || source == MediaSource.RecentlyAdded -> Grouping.None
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
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        // Nothing to sort: shown again only when a filter is what emptied the list.
                        if (!list.isNullOrEmpty() || filter != KindFilter.All) Box {
                            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Outlined.Sort, "Sort and filter") }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                if (source != MediaSource.RecentlyAdded) {
                                    Text(
                                        "Sort",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                    )
                                    AlbumSort.entries.forEach { option ->
                                        DropdownMenuItem(
                                            text = { Text(option.label) },
                                            leadingIcon = { RadioButton(selected = option == sort, onClick = null) },
                                            modifier = Modifier.choice(option == sort),
                                            onClick = {
                                                sortMenu = false
                                                scope.launch { container.settings.setAlbumSort(option) }
                                            },
                                        )
                                    }
                                }
                                if (source != MediaSource.Videos) {
                                    if (source != MediaSource.RecentlyAdded) HorizontalDivider()
                                    Text(
                                        "Show",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                    )
                                    KindFilter.entries.forEach { option ->
                                        DropdownMenuItem(
                                            text = { Text(option.label) },
                                            leadingIcon = { RadioButton(selected = option == filter, onClick = null) },
                                            modifier = Modifier.choice(option == filter),
                                            onClick = {
                                                sortMenu = false
                                                scope.launch { container.settings.setAlbumFilter(option) }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        if (source is MediaSource.Folder || source is MediaSource.UserAlbum) {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More options") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    if (source is MediaSource.Folder) {
                                        val hidden = source.bucketId in settings.hiddenBuckets
                                        DropdownMenuItem(
                                            text = { Text("Show in Photos") },
                                            trailingIcon = { Checkbox(checked = !hidden, onCheckedChange = null) },
                                            modifier = Modifier.semantics {
                                                role = Role.Checkbox
                                                toggleableState = ToggleableState(!hidden)
                                            },
                                            onClick = {
                                                menu = false
                                                scope.launch { container.settings.setBucketHidden(source.bucketId, !hidden) }
                                            },
                                        )
                                    }
                                    if (source is MediaSource.UserAlbum) {
                                        DropdownMenuItem(
                                            text = { Text("Rename album") },
                                            leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                                            onClick = {
                                                menu = false
                                                renaming = true
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete album") },
                                            leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                            onClick = {
                                                menu = false
                                                deleting = true
                                            },
                                        )
                                    }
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
                LibrarySelectionBar(
                    list.orEmpty().filter { it.id in selection },
                    userAlbumId = (source as? MediaSource.UserAlbum)?.albumId,
                ) { selection = emptySet() }
            }
        },
    ) { padding ->
        when {
            list == null -> Loading(Modifier.padding(padding))
            list.isEmpty() -> EmptyMessage(
                when {
                    source is MediaSource.UserAlbum && filter == KindFilter.All ->
                        "No photos yet. Select photos anywhere and tap Album to add them."
                    filter != KindFilter.All -> "No ${filter.label.lowercase()} here"
                    source == MediaSource.Favorites -> "No favorites yet. Tap the star on a photo or video to add it here."
                    source == MediaSource.Videos -> "No videos yet. Videos you record or save show up here."
                    source == MediaSource.Screenshots -> "No screenshots yet"
                    else -> "Nothing here yet"
                },
                Modifier.padding(padding),
            ) {
                if (filter != KindFilter.All) {
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { scope.launch { container.settings.setAlbumFilter(KindFilter.All) } }) { Text("Show all") }
                }
            }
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

    if (renaming && source is MediaSource.UserAlbum) {
        TextInputDialog(
            title = "Rename album",
            initial = title,
            confirm = "Rename",
            onDismiss = { renaming = false },
            // Its own name is fine (only the case changes, say); another album's isn't.
            error = { albumNameError(it, userAlbums.filter { a -> a.id != source.albumId }.map { a -> a.name }) },
            onConfirm = { name ->
                renaming = false
                container.changeAlbums(actions) { container.library.rename(source.albumId, name) }
            },
        )
    }
    if (deleting && source is MediaSource.UserAlbum) {
        ConfirmDialog(
            title = "Delete album?",
            text = "The album \"$title\" is removed. Its photos and videos stay on your device.",
            confirm = "Delete album",
            onDismiss = { deleting = false },
            onConfirm = {
                deleting = false
                appState.pop()
                container.changeAlbums(actions) {
                    container.library.delete(source.albumId)
                    actions.message("Album deleted")
                }
            },
        )
    }
}

@Composable
fun TrashScreen() {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val items by container.media.trash.collectAsStateWithLifecycle()
    var selection by rememberSelection()
    var confirm by remember { mutableStateOf<List<MediaItem>?>(null) }
    var menu by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val list = items
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }
    PruneSelection(list, selection) { selection = it }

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
            text = (if (toDelete.size == 1) "This item" else "These items") + " will be deleted from your device. This can't be undone.",
            confirm = "Delete",
            onDismiss = { confirm = null },
            onConfirm = {
                confirm = null
                // Only what is still in the trash now: an item restored while the dialog was open
                // (by another app, or the system) is back in the library and must not be erased.
                val stillTrashed = container.media.trash.value.orEmpty().mapTo(HashSet()) { it.id }
                val now = toDelete.filter { it.id in stillTrashed }
                if (now.isNotEmpty()) actions.deleteForever(now) { selection = emptySet() }
            },
        )
    }
}

@Composable
private fun Loading(modifier: Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** Says which menu entry is on: a RadioButton without its own click is invisible to TalkBack. */
private fun Modifier.choice(on: Boolean) = semantics {
    role = Role.RadioButton
    selected = on
}

@Composable
private fun EmptyMessage(text: String, modifier: Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.PhotoLibrary, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action()
    }
}
