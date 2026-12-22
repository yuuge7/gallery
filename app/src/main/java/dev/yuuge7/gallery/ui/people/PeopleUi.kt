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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.yuuge7.gallery.ui.MediaAccess
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.mediaAccess
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import coil3.compose.AsyncImage
import dev.yuuge7.gallery.data.FaceThumb
import dev.yuuge7.gallery.data.faces.FaceIndexWorker
import dev.yuuge7.gallery.data.faces.People
import dev.yuuge7.gallery.data.faces.PeopleCounts
import dev.yuuge7.gallery.data.faces.PersonRow
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.openAppSettings
import dev.yuuge7.gallery.ui.Tab
import dev.yuuge7.gallery.ui.common.LibrarySelectionBar
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.PruneSelection
import dev.yuuge7.gallery.ui.common.SelectionTopBar
import dev.yuuge7.gallery.ui.common.rememberSelection
import dev.yuuge7.gallery.ui.common.TextInputDialog
import dev.yuuge7.gallery.ui.common.nameLength
import dev.yuuge7.gallery.ui.grid.Grouping
import dev.yuuge7.gallery.ui.grid.MediaGrid
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

@Composable
fun FaceAvatar(person: PersonRow, size: Dp, modifier: Modifier = Modifier) {
    val mediaId = person.coverMediaId
    // A name is always written next to the face.
    val description = if (person.name == null) "Unnamed person" else null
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
                model = FaceThumb(uri, person.left, person.top, person.right, person.bottom, person.coverVersion ?: 0),
                contentDescription = description,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(Icons.Outlined.Face, description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Horizontal strip of round faces with names underneath. */
@Composable
fun PeopleRow(
    people: List<PersonRow>,
    onOpen: (PersonRow) -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
    unnamedLabel: String = "",
) {
    LazyRow(contentPadding = contentPadding, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Keys stay unique even if a caller lists someone twice (a collage repeats a face).
        items(people, key = { "${it.id}-${it.left}-${it.top}" }) { person ->
            Column(
                Modifier
                    .width(76.dp)
                    .clickable(role = Role.Button) { onOpen(person) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FaceAvatar(person, 72.dp)
                Spacer(Modifier.height(6.dp))
                Text(
                    person.name ?: unnamedLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (person.name == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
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
    // One source for both "who" and "loaded yet", so a page whose person is gone leaves at once and
    // a restored page never leaves before the people are read.
    val rows by people.loaded.collectAsStateWithLifecycle()
    val loaded = rows != null
    val person = rows?.firstOrNull { it.id == personId }
    val mediaFlow = remember(personId) { people.mediaOf(personId) }
    val items by mediaFlow.collectAsStateWithLifecycle(initialValue = null)
    var selection by rememberSelection()
    var renaming by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var mergeWith by remember { mutableStateOf<PersonRow?>(null) }
    var menu by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val list = items
    // A photo trashed or deleted elsewhere must not stay counted in "2 selected" or "Not this person".
    PruneSelection(list, selection) { selection = it }

    // The person can disappear (merged elsewhere, all photos removed, face grouping turned off, or
    // gone while the app was closed and this page restored); leave the page then.
    LaunchedEffect(person, loaded) {
        if (person != null) seen = true
        else if (seen || loaded) appState.pop()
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
                                person?.name?.let { name ->
                                    DropdownMenuItem(
                                        text = { Text("Remove name") },
                                        onClick = {
                                            menu = false
                                            container.appScope.launch { people.rename(personId, "") }
                                            actions.messageWithUndo("Name removed") {
                                                container.appScope.launch { people.rename(personId, name) }
                                            }
                                        },
                                    )
                                }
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
                                        container.appScope.launch { people.setHidden(personId, hide) }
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
                        val removal = container.appScope.async { people.exclude(personId, ids) }
                        actions.messageWithUndo(if (ids.size == 1) "Removed 1 photo from this person" else "Removed ${ids.size} photos from this person") {
                            container.appScope.launch { people.undo(removal.await()) }
                        }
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
                leadingCount = if (list.isEmpty()) 2 else 1,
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
                            Column(Modifier.clickable(onClickLabel = if (p.name == null) "Add a name" else "Rename", role = Role.Button) { renaming = true }) {
                                Text(
                                    p.name ?: "Add a name",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = if (p.name == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (list.size == 1) "1 photo" else "${list.size} photos",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (list.isEmpty()) {
                        item(key = "person-empty", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "None of this person's photos can be shown: they are in the trash, or Gallery " +
                                    "can only see the photos you picked.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                            )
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
            error = ::personNameError,
            onConfirm = {
                renaming = false
                container.appScope.launch { people.rename(personId, it) }
            },
        )
    }
    mergeWith?.let { other ->
        ConfirmDialog(
            title = "Combine these people?",
            text = mergeText(other, person?.name),
            confirm = "Combine",
            onDismiss = { mergeWith = null },
            onConfirm = {
                mergeWith = null
                merging = false
                // Pull the other person into this one, so this page stays valid.
                container.appScope.launch { people.merge(from = other.id, into = personId) }
                actions.message("Combined")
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
                    "Most alike first. Their photos will be combined.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(12.dp))
                val candidates by produceState<List<PersonRow>?>(null, personId) { value = people.likelySame(personId) }
                val list = candidates
                if (list == null) {
                    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (list.isEmpty()) {
                    Text(
                        "There is nobody else to combine with yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(96.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(list, key = { it.id }) { other ->
                            PersonTile(other, avatar = 72.dp) { mergeWith = other }
                        }
                    }
                }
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
    // With limited access only people in the picked photos can show: say that, not "finding faces".
    val partial = mediaAccess(LocalContext.current) == MediaAccess.Partial
    val hint = if (partial && emptyHint != null) "Allow access to all photos to see the people in them." else emptyHint
    if (people.isEmpty() && hint == null) return
    Column {
        Row(
            // The button carries its own inner padding, so it may sit closer to the edge than the
            // title, but never past it (padding can't be negative: Collections passes 0).
            Modifier.padding(start = horizontalPadding, end = (horizontalPadding - 12.dp).coerceAtLeast(0.dp), top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (people.isNotEmpty()) TextButton(onClick = { appState.tab = Tab.People }) { Text("See all") }
        }
        Spacer(Modifier.height(4.dp))
        if (people.isEmpty()) {
            Text(
                hint.orEmpty(),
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

/** A face with a name (if any) and how many photos the person is in. */
@Composable
fun PersonTile(person: PersonRow, avatar: Dp = 88.dp, onOpen: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            // Dimmed is how a hidden person looks; TalkBack says it.
            .semantics(mergeDescendants = true) { if (person.hidden) stateDescription = "Hidden" }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FaceAvatar(person, avatar, Modifier.alpha(if (person.hidden) 0.45f else 1f))
        Spacer(Modifier.height(6.dp))
        person.name?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Text(
            if (person.photoCount == 1) "1 photo" else "${person.photoCount} photos",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The People tab: everyone seen in at least [People.MIN_PHOTOS] photos, and everyone named (see [PeopleCounts.isShown]). */
@Composable
fun PeopleScreen(partial: Boolean, navBar: @Composable () -> Unit) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val visible by container.people.visible.collectAsStateWithLifecycle()
    val all by container.people.all.collectAsStateWithLifecycle()
    // Hidden people who would be listed if shown again (named ones too, whatever their photo count).
    val hidden = remember(all) { all.filter { it.hidden && PeopleCounts.isShown(it.copy(hidden = false)) } }
    // Groups too small to list yet, so a face found in 2-4 photos isn't simply missing without a word.
    val small = remember(all) { all.count { !it.hidden && it.photoCount > 0 && !PeopleCounts.isShown(it) } }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val work by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(FaceIndexWorker.WORK_NAME) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val running = work.firstOrNull { it.state == WorkInfo.State.RUNNING }
    val done = running?.progress?.getInt(FaceIndexWorker.KEY_DONE, 0) ?: 0
    val total = running?.progress?.getInt(FaceIndexWorker.KEY_TOTAL, 0) ?: 0

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("People") },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
                if (partial) {
                    // Counts and lists cover only the photos the user picked; say so.
                    Text(
                        "Gallery can only see the photos you picked, so only the people in them are shown.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (total > 0) {
                    Text(
                        "Looking for faces: $done of $total photos",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    LinearProgressIndicator(
                        progress = { done.toFloat() / total },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        },
        bottomBar = navBar,
    ) { padding ->
        if (visible.isEmpty() && hidden.isEmpty()) {
            val context = LocalContext.current
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Outlined.People,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(72.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    when {
                        !settings.faceGrouping -> "Turn on \"Group similar faces\" in Settings to see people here."
                        partial -> "Allow access to all photos to see the people in them."
                        rememberFindingFaces() ->
                            "Gallery is finding faces on this device. Everyone seen in at least ${People.MIN_PHOTOS} photos will show up here."
                        else -> NOBODY_YET
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                // Straight to the place that changes it, not a description of the way there.
                when {
                    !settings.faceGrouping -> TextButton(onClick = { appState.push(Route.Settings) }) { Text("Open settings") }
                    partial -> TextButton(onClick = { openAppSettings(context) }) { Text("Allow all in settings") }
                }
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(visible, key = { it.id }) { person ->
                PersonTile(person) { appState.push(Route.Person(person.id)) }
            }
            if (hidden.isNotEmpty()) {
                item(key = "hidden", span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(onClick = { showHidden = !showHidden }, modifier = Modifier.padding(top = 8.dp)) {
                        Text(if (showHidden) "Hide hidden people" else "Show hidden people (${hidden.size})")
                    }
                }
                if (showHidden) {
                    items(hidden, key = { "hidden-${it.id}" }) { person ->
                        PersonTile(person) { appState.push(Route.Person(person.id)) }
                    }
                }
            }
            if (small > 0) {
                item(key = "small", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        if (small == 1) "1 more person seen in fewer than ${People.MIN_PHOTOS} photos isn't listed yet."
                        else "$small more people seen in fewer than ${People.MIN_PHOTOS} photos aren't listed yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

/** What combining [other] into a person named [keptName] (null: no name yet) does, for its confirmation. */
internal fun mergeText(other: PersonRow, keptName: String?): String {
    val photos = "${other.photoCount} ${if (other.photoCount == 1) "photo" else "photos"}"
    val name = when {
        other.name == null -> ""
        keptName == null -> " This person will be called \"${other.name}\"."
        else -> " The name \"${other.name}\" will be dropped; this person stays \"$keptName\"."
    }
    return "$photos will be added to this person.$name This can't be undone."
}

/** Shown when every photo was looked at and there is nobody to list. */
const val NOBODY_YET = "Nobody is in at least ${People.MIN_PHOTOS} photos yet. New photos are looked at automatically."

/** True while photos are being looked at for faces, or about to be. */
@Composable
fun rememberFindingFaces(): Boolean {
    val context = LocalContext.current
    // Null until read: "finding" is then the safer thing to say than "nobody".
    val work by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(FaceIndexWorker.WORK_NAME) }
        .collectAsStateWithLifecycle(initialValue = null)
    return work?.any { !it.state.isFinished } ?: true
}

private const val MAX_PERSON_NAME = 50

/** Names are shown on avatars, widgets and search chips: a long one only gets cut off. */
fun personNameError(name: String): String? =
    if (name.nameLength() > MAX_PERSON_NAME) "Use at most $MAX_PERSON_NAME characters" else null
