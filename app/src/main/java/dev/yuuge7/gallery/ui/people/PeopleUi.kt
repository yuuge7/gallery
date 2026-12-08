package dev.yuuge7.gallery.ui.people

import android.content.ContentUris
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.yuuge7.gallery.data.FaceThumb
import dev.yuuge7.gallery.data.faces.PersonRow
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.common.LibrarySelectionBar
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.SelectionTopBar
import dev.yuuge7.gallery.ui.common.TextInputDialog
import dev.yuuge7.gallery.ui.grid.Grouping
import dev.yuuge7.gallery.ui.grid.MediaGrid
import kotlinx.coroutines.launch

@Composable
fun FaceAvatar(person: PersonRow, size: Dp, modifier: Modifier = Modifier) {
    val mediaId = person.coverMediaId
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (mediaId != null && person.left != null && person.top != null && person.right != null && person.bottom != null) {
            val uri = remember(mediaId) {
                ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), mediaId)
            }
            AsyncImage(
                model = FaceThumb(uri, person.left, person.top, person.right, person.bottom),
                contentDescription = person.name ?: "Unnamed person",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(Icons.Outlined.Face, person.name ?: "Unnamed person", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Horizontal strip of round faces with names underneath. */
@Composable
fun PeopleRow(people: List<PersonRow>, onOpen: (PersonRow) -> Unit, contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp)) {
    LazyRow(contentPadding = contentPadding, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(people, key = { it.id }) { person ->
            Column(
                Modifier
                    .width(76.dp)
                    .clickable { onOpen(person) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FaceAvatar(person, 72.dp)
                Spacer(Modifier.height(6.dp))
                Text(
                    person.name ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun PersonScreen(personId: Long) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val people = container.people
    val scope = rememberCoroutineScope()
    val personFlow = remember(personId) { people.person(personId) }
    val person by personFlow.collectAsStateWithLifecycle(initialValue = null)
    val mediaFlow = remember(personId) { people.mediaOf(personId) }
    val items by mediaFlow.collectAsStateWithLifecycle(initialValue = null)
    val everyone by people.visible.collectAsStateWithLifecycle()
    var selection by remember { mutableStateOf(emptySet<Long>()) }
    var renaming by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val list = items

    // The person can disappear (merged elsewhere, all photos removed); leave the page then.
    LaunchedEffect(person) {
        if (person != null) seen = true
        else if (seen) appState.pop()
    }
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (selection.isEmpty()) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { appState.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    },
                    title = {},
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More options") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (person?.name == null) "Add a name" else "Rename") },
                                    onClick = {
                                        menu = false
                                        renaming = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Same person as…") },
                                    onClick = {
                                        menu = false
                                        merging = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (person?.hidden == true) "Show this person" else "Hide this person") },
                                    onClick = {
                                        menu = false
                                        val hide = person?.hidden != true
                                        scope.launch { people.setHidden(personId, hide) }
                                        if (hide) {
                                            actions.message("Hidden from People")
                                            appState.pop()
                                        }
                                    },
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            } else {
                SelectionTopBar(selection.size, onClear = { selection = emptySet() }) {
                    IconButton(onClick = {
                        val ids = selection.toList()
                        selection = emptySet()
                        scope.launch { people.exclude(personId, ids) }
                        actions.message(if (ids.size == 1) "Removed 1 photo from this person" else "Removed ${ids.size} photos from this person")
                    }) {
                        Icon(Icons.Outlined.PersonRemove, "Not this person")
                    }
                }
            }
        },
        bottomBar = {
            if (selection.isNotEmpty()) {
                LibrarySelectionBar(list.orEmpty().filter { it.id in selection }) { selection = emptySet() }
            }
        },
    ) { padding ->
        val p = person
        when {
            list == null || p == null -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding), contentAlignment = Alignment.Center
            ) { CircularProgressIndicator() }

            else -> MediaGrid(
                items = list,
                columns = 3,
                grouping = Grouping.Day,
                state = gridState,
                selection = selection,
                onSelectionChange = { selection = it },
                onOpen = { appState.openViewer(mediaFlow, list, it) },
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 8.dp),
                leadingCount = 1,
                leading = {
                    item(key = "person-header", span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FaceAvatar(p, 72.dp)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.clickable { renaming = true }) {
                                Text(
                                    p.name ?: "Add a name",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = if (p.name == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    if (list.size == 1) "1 photo" else "${list.size} photos",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
            )
        }
    }

    if (renaming) {
        TextInputDialog(
            title = if (person?.name == null) "Add a name" else "Rename",
            initial = person?.name.orEmpty(),
            confirm = "Done",
            onDismiss = { renaming = false },
            onConfirm = {
                renaming = false
                scope.launch { people.rename(personId, it) }
            },
        )
    }
    if (merging) {
        ModalBottomSheet(onDismissRequest = { merging = false }) {
            Column(Modifier.navigationBarsPadding()) {
                Text(
                    "Same person as…",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                Text(
                    "Their photos will be combined.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(12.dp))
                PeopleRow(
                    people = everyone.filter { it.id != personId },
                    onOpen = { other ->
                        merging = false
                        // Pull the other person into this one, so this page stays valid.
                        scope.launch { people.merge(from = other.id, into = personId) }
                        actions.message("Combined")
                    },
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** "People" section shared by Search and Collections. */
@Composable
fun PeopleSection(title: String, emptyHint: String?, horizontalPadding: Dp = 16.dp) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val people by container.people.visible.collectAsStateWithLifecycle()
    if (people.isEmpty() && emptyHint == null) return
    Column {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = horizontalPadding, end = horizontalPadding, top = 24.dp, bottom = 12.dp),
        )
        if (people.isEmpty()) {
            Text(
                emptyHint.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = horizontalPadding),
            )
        } else {
            PeopleRow(
                people,
                onOpen = { appState.push(Route.Person(it.id)) },
                contentPadding = PaddingValues(horizontal = horizontalPadding),
            )
        }
    }
}
