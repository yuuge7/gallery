package dev.yuuge7.gallery.ui.albums

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.AppContainer
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.library.UserAlbum
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.common.TextInputDialog
import dev.yuuge7.gallery.ui.common.nameLength
import dev.yuuge7.gallery.ui.common.Thumbnail
import kotlinx.coroutines.launch

/** Longest album name accepted; it is only a label in the app's database. */
const val MAX_ALBUM_NAME = 80

fun albumNameError(name: String, taken: Collection<String> = emptyList()): String? = when {
    name.nameLength() > MAX_ALBUM_NAME -> "Use at most $MAX_ALBUM_NAME characters"
    // Two albums with one name look the same everywhere they are listed.
    taken.any { it.trim().equals(name.trim(), ignoreCase = true) } -> "You already have an album with this name"
    else -> null
}

/**
 * Adds [items] to one of the user's albums, or to a new one. Photos are not copied or moved:
 * an album only lists them.
 */
@Composable
fun AlbumPickerSheet(items: List<MediaItem>, onDismiss: () -> Unit, onDone: () -> Unit = {}) {
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val albums by container.library.albums.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    val count = if (items.size == 1) "1 item" else "${items.size} items"

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(Modifier.navigationBarsPadding()) {
            Text(
                "Add to album",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            LazyColumn(Modifier.fillMaxWidth()) {
                item {
                    PickerRow(title = "New album", subtitle = null, cover = null, icon = true) { creating = true }
                }
                items(albums, key = { it.id }) { album ->
                    PickerRow(album.name, if (album.items.size == 1) "1 item" else "${album.items.size} items", album.cover) {
                        onDismiss()
                        container.changeAlbums(actions) {
                            val added = container.library.addTo(album.id, items)
                            actions.message(
                                when (added) {
                                    0 -> if (items.size == 1) "Already in ${album.name}" else "All already in ${album.name}"
                                    1 -> "Added 1 item to ${album.name}"
                                    else -> "Added $added items to ${album.name}"
                                }
                            )
                        }
                        onDone()
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
    if (creating) {
        TextInputDialog(
            title = "New album",
            initial = "",
            confirm = "Create",
            onDismiss = { creating = false },
            error = { albumNameError(it, albums.map { a -> a.name }) },
            onConfirm = { name ->
                creating = false
                onDismiss()
                container.changeAlbums(actions) {
                    container.library.createAlbum(name, items)
                    actions.message("Added $count to ${name.trim()}")
                }
                onDone()
            },
        )
    }
}

/** Changes albums even if the screen is left meanwhile, and says so when the change can't be saved. */
fun AppContainer.changeAlbums(actions: MediaActions, change: suspend () -> Unit) {
    appScope.launch {
        try {
            change()
        } catch (e: SQLiteException) {
            Log.w("UserAlbums", "Album change failed", e)
            actions.message("Couldn't save the album. Is there enough free space?")
        }
    }
}

@Composable
private fun PickerRow(title: String, subtitle: String?, cover: MediaItem?, icon: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumCover(cover, Modifier.size(48.dp), icon = if (icon) Icons.Outlined.Add else Icons.Outlined.PhotoAlbum)
        Spacer(Modifier.size(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun AlbumCover(
    cover: MediaItem?,
    modifier: Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Outlined.PhotoAlbum,
    corner: androidx.compose.ui.unit.Dp = 12.dp,
) {
    if (cover != null) {
        Thumbnail(cover, modifier.clip(RoundedCornerShape(corner)))
    } else {
        Box(
            modifier
                .clip(RoundedCornerShape(corner))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) }
    }
}

/** A user album in the Collections grid. */
@Composable
fun UserAlbumCard(album: UserAlbum, onOpen: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onOpen)
    ) {
        AlbumCover(
            album.cover,
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            corner = 16.dp,
        )
        Text(
            album.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, start = 2.dp),
        )
        Text(
            if (album.items.size == 1) "1 item" else "${album.items.size} items",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
        )
    }
}

/** The "New album" card: an empty album the user fills from any grid. */
@Composable
fun NewAlbumCard(onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Add, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
        }
        Text(
            "New album",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 8.dp, start = 2.dp, bottom = 4.dp),
        )
        Box(Modifier.fillMaxSize())
    }
}
