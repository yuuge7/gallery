package dev.yuuge7.gallery.ui.common

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.yuuge7.gallery.data.Album
import dev.yuuge7.gallery.data.MediaFolders
import dev.yuuge7.gallery.data.MediaItem

/**
 * Copy or move [items] into an existing device folder or a new one under Pictures/.
 * Only folders MediaStore accepts these items in are offered (not e.g. Music/ or the storage root).
 */
@Composable
fun FolderPickerSheet(
    albums: List<Album>,
    items: List<MediaItem>,
    initialMove: Boolean = false,
    onDismiss: () -> Unit,
    onPick: (relativePath: String, move: Boolean) -> Unit,
) {
    var move by remember { mutableStateOf(initialMove) }
    var creating by remember { mutableStateOf(false) }
    val targets = remember(albums, items) { albums.filter { MediaFolders.acceptsAll(it.relativePath, items) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.navigationBarsPadding()) {
            Text(
                "Add to folder",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            SingleChoiceSegmentedButtonRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
            ) {
                SegmentedButton(
                    selected = !move,
                    onClick = { move = false },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Copy") }
                SegmentedButton(
                    selected = move,
                    onClick = { move = true },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Move") }
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { creating = true }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.CreateNewFolder, null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.size(16.dp))
                        Text("New folder", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                items(targets, key = { it.bucketId }) { album ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onPick(album.relativePath, move) }
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Thumbnail(
                            album.cover,
                            Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp)),
                            fallbacks = album.fallbacks,
                        )
                        Spacer(Modifier.size(16.dp))
                        Column {
                            Text(album.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                album.relativePath.trimEnd('/'),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
    if (creating) {
        TextInputDialog(
            title = "New folder",
            initial = "",
            confirm = "Create",
            onDismiss = { creating = false },
            // The sheet's window covers the app's snackbar, so say what's wrong in the dialog itself.
            error = { MediaActions.nameError(it) },
            onConfirm = { name ->
                creating = false
                onPick("Pictures/${MediaActions.cleanFileName(name)}/", move)
            },
        )
    }
}

/** Blank, or only invisible characters (zero-width space, joiners): a name that would show as nothing. */
fun String.isBlankName(): Boolean = all { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }

/** Length of a trimmed name as a person counts it: an emoji is one character, not two. */
fun String.nameLength(): Int = trim().let { it.codePointCount(0, it.length) }

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    confirm: String,
    onDismiss: () -> Unit,
    label: String = "Name",
    /** Why [onConfirm] can't take this text, shown under the field; null when it can. */
    error: (String) -> String? = { null },
    onConfirm: (String) -> Unit,
) {
    // The current name comes selected, so typing replaces it; the keyboard opens with the dialog.
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val text = field.text
    val problem = if (text.isBlankName()) null else error(text)
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                label = { Text(label) },
                singleLine = true,
                isError = problem != null,
                supportingText = problem?.let { { Text(it) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
            // Here, after the field: the requester must be attached before it is asked for focus.
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = !text.isBlankName() && problem == null) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
