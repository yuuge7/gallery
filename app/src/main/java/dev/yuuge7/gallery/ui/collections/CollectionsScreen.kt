package dev.yuuge7.gallery.ui.collections

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import dev.yuuge7.gallery.ui.albums.changeAlbums
import dev.yuuge7.gallery.ui.common.BarLabel
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.grid.OnPhotoScrim
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.Album
import dev.yuuge7.gallery.data.MediaFolders
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.common.Thumbnail
import dev.yuuge7.gallery.ui.common.TextInputDialog
import dev.yuuge7.gallery.ui.albums.NewAlbumCard
import dev.yuuge7.gallery.ui.albums.UserAlbumCard
import dev.yuuge7.gallery.ui.albums.albumNameError
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Place
import dev.yuuge7.gallery.ui.people.PeopleSection
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import dev.yuuge7.gallery.ui.grid.columnsFor

@Composable
fun CollectionsScreen(navBar: @Composable () -> Unit) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val albums by container.media.albums.collectAsStateWithLifecycle()
    // Folders sharing a name (Pictures/Trip and Movies/Trip) show where they are, or they look the same.
    val sharedNames = remember(albums) { MediaFolders.sharedNames(albums) }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val userAlbums by container.library.albums.collectAsStateWithLifecycle()
    var creatingAlbum by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Collections") },
                actions = {
                    IconButton(onClick = { appState.push(Route.Settings) }) { Icon(Icons.Outlined.Settings, "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = navBar,
    ) { padding ->
        // Two columns on a phone held upright, more on wider windows (see columnsFor).
        val widthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columnsFor(2, widthDp)),
            state = gridState,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item { ShortcutTile(Icons.Outlined.StarBorder, "Favorites") { appState.push(Route.Album(MediaSource.Favorites)) } }
            item { ShortcutTile(Icons.Outlined.VideoLibrary, "Videos") { appState.push(Route.Album(MediaSource.Videos)) } }
            item { ShortcutTile(Icons.Outlined.History, "Recently added") { appState.push(Route.Album(MediaSource.RecentlyAdded)) } }
            item { ShortcutTile(Icons.Outlined.ContentCopy, "Duplicates") { appState.push(Route.Duplicates) } }
            item { ShortcutTile(Icons.Outlined.Place, "Places") { appState.push(Route.Places) } }
            item { ShortcutTile(Icons.Outlined.Delete, "Trash") { appState.push(Route.Trash) } }

            item(span = { GridItemSpan(maxLineSpan) }, key = "people") {
                // The grid already pads 16dp on each side.
                PeopleSection(title = "People", emptyHint = null, horizontalPadding = 0.dp)
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "Albums",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
            }
            item(key = "new-album") { NewAlbumCard { creatingAlbum = true } }
            items(userAlbums, key = { "user-${it.id}" }) { album ->
                UserAlbumCard(album) { appState.push(Route.Album(MediaSource.UserAlbum(album.id, album.name))) }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "On this device",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
            }
            items(albums, key = { "folder-${it.bucketId}" }) { album ->
                AlbumCard(
                    album = album,
                    location = if (album.name in sharedNames) MediaFolders.parentName(album.relativePath) else null,
                    hiddenFromPhotos = album.bucketId in settings.hiddenBuckets,
                    onOpen = {
                        appState.push(Route.Album(MediaSource.Folder(album.bucketId, album.name, album.relativePath)))
                    },
                    onToggleHidden = { hidden -> scope.launch { container.settings.setBucketHidden(album.bucketId, hidden) } },
                )
            }
        }
    }
    if (creatingAlbum) {
        NewAlbumDialog(onDismiss = { creatingAlbum = false }) { id, name ->
            appState.push(Route.Album(MediaSource.UserAlbum(id, name)))
        }
    }
}

@Composable
private fun NewAlbumDialog(onDismiss: () -> Unit, onCreated: (Long, String) -> Unit) {
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val albums by container.library.albums.collectAsStateWithLifecycle()
    TextInputDialog(
        title = "New album",
        initial = "",
        confirm = "Create",
        onDismiss = onDismiss,
        error = { albumNameError(it, albums.map { a -> a.name }) },
        onConfirm = { name ->
            onDismiss()
            container.changeAlbums(actions) {
                val id = container.library.createAlbum(name, emptyList())
                withContext(Dispatchers.Main) { onCreated(id, name.trim()) }
            }
        },
    )
}

@Composable
private fun ShortcutTile(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            BarLabel(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun AlbumCard(
    album: Album,
    /** Where the folder is, shown when another folder has the same name; null otherwise. */
    location: String?,
    hiddenFromPhotos: Boolean,
    onOpen: () -> Unit,
    onToggleHidden: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .combinedClickable(onClick = onOpen, onLongClickLabel = "Folder options", onLongClick = { menu = true })
        ) {
            Box {
                Thumbnail(
                    album.cover,
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(16.dp)),
                    fallbacks = album.fallbacks,
                )
                if (hiddenFromPhotos) {
                    Icon(
                        Icons.Outlined.VisibilityOff,
                        contentDescription = "Hidden from Photos",
                        tint = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .background(OnPhotoScrim, CircleShape)
                            .padding(4.dp)
                            .size(20.dp),
                    )
                }
            }
            Text(
                album.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp, start = 2.dp),
            )
            Text(
                (if (album.count == 1) "1 item" else "${album.count} items") + location?.let { " · in $it" }.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(if (hiddenFromPhotos) "Show in Photos" else "Hide from Photos") },
                leadingIcon = {
                    Icon(if (hiddenFromPhotos) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, null)
                },
                onClick = {
                    menu = false
                    onToggleHidden(!hiddenFromPhotos)
                },
            )
        }
    }
}
