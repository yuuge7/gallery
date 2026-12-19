package dev.yuuge7.gallery.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddToPhotos
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.albums.AlbumPickerSheet
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import dev.yuuge7.gallery.ui.albums.changeAlbums

@Composable
fun SelectionTopBar(count: Int, onClear: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClear) { Icon(Icons.Filled.Close, "Clear selection") }
        },
        title = { Text("$count selected") },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

data class BarAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

@Composable
fun SelectionBottomBar(actions: List<BarAction>) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(min = 80.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { action ->
                Column(
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.Button, onClick = action.onClick)
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(action.icon, contentDescription = null)
                    Spacer(Modifier.height(4.dp))
                    BarLabel(action.label)
                }
            }
        }
    }
}

/**
 * Share / Favorite / Add to album / Add to folder / Zip / Delete for a selection in any library grid.
 * Inside a user album ([userAlbumId]), "Album" becomes "Remove" (from that album only).
 */
@Composable
fun LibrarySelectionBar(selected: List<MediaItem>, userAlbumId: Long? = null, onDone: () -> Unit) {
    val actions = LocalMediaActions.current
    val container = LocalAppContainer.current
    var picker by remember { mutableStateOf(false) }
    var albumPicker by remember { mutableStateOf(false) }
    val allFavorite = selected.isNotEmpty() && selected.all { it.isFavorite }
    SelectionBottomBar(
        listOf(
            BarAction(Icons.Outlined.Share, "Share") { actions.share(selected) },
            BarAction(if (allFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder, if (allFavorite) "Unfavorite" else "Favorite") {
                actions.setFavorite(selected, !allFavorite, onDone)
            },
            if (userAlbumId != null) {
                BarAction(Icons.Outlined.RemoveCircleOutline, "Remove") {
                    val n = selected.size
                    container.changeAlbums(actions) {
                        container.library.removeFrom(userAlbumId, selected)
                        actions.message(if (n == 1) "Removed from album" else "$n items removed from album")
                    }
                    onDone()
                }
            } else {
                BarAction(Icons.Outlined.PhotoAlbum, "Album") { albumPicker = true }
            },
            BarAction(Icons.Outlined.AddToPhotos, "Folder") { picker = true },
            BarAction(Icons.Outlined.FolderZip, "Zip") { actions.archive(selected, onDone) },
            BarAction(Icons.Outlined.Delete, "Delete") { actions.trash(selected, onDone) },
        )
    )
    if (albumPicker) {
        AlbumPickerSheet(selected, onDismiss = { albumPicker = false }, onDone = onDone)
    }
    if (picker) {
        val albums by container.media.albums.collectAsState()
        // The folder everything selected is already in: copying there only makes duplicates, and
        // moving there does nothing.
        val sharedBucket = selected.map { it.bucketId }.distinct().singleOrNull()
        FolderPickerSheet(
            albums = albums.filter { it.bucketId != sharedBucket },
            items = selected,
            onDismiss = { picker = false },
            onPick = { path, move ->
                picker = false
                if (move) actions.moveTo(selected, path, onDone) else {
                    actions.copyTo(selected, path)
                    onDone()
                }
            },
        )
    }
}

/**
 * A selection of media ids kept, like the screen it is on, when Android ends the process in the
 * background. One bigger than [MAX_SAVED_SELECTION] is dropped then: saved state has a size limit.
 */
@Composable
fun rememberSelection(vararg inputs: Any?): MutableState<Set<Long>> =
    rememberSaveable(*inputs, saver = SelectionSaver) { mutableStateOf(emptySet()) }

const val MAX_SAVED_SELECTION = 5_000

private val SelectionSaver: Saver<MutableState<Set<Long>>, LongArray> = Saver(
    save = { state -> state.value.takeIf { it.size <= MAX_SAVED_SELECTION }?.toLongArray() ?: LongArray(0) },
    restore = { mutableStateOf(it.toSet()) },
)

/**
 * Drops selected ids that are no longer in [items] (deleted, moved or filtered away elsewhere).
 * MediaGrid does this too, but it isn't shown while the list is empty, and then "3 selected" would
 * stay up over the empty screen with actions for nothing. Null [items] (still loading) keeps it.
 */
@Composable
fun PruneSelection(items: List<MediaItem>?, selection: Set<Long>, onChange: (Set<Long>) -> Unit) {
    val current by rememberUpdatedState(selection)
    val change by rememberUpdatedState(onChange)
    LaunchedEffect(items) {
        val list = items ?: return@LaunchedEffect
        val selected = current
        if (selected.isEmpty()) return@LaunchedEffect
        val present = list.mapTo(HashSet(list.size)) { it.id }
        if (selected.any { it !in present }) change(selected.filterTo(HashSet()) { it in present })
    }
}
