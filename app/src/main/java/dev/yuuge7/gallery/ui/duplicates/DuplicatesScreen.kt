package dev.yuuge7.gallery.ui.duplicates

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.formatSize
import dev.yuuge7.gallery.data.library.DuplicateGroup
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.common.BarLabel
import dev.yuuge7.gallery.ui.grid.OnPhotoScrim
import dev.yuuge7.gallery.ui.liveItems
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.SelectionBottomBar
import dev.yuuge7.gallery.ui.common.rememberSelection
import dev.yuuge7.gallery.ui.common.BarAction
import dev.yuuge7.gallery.ui.common.Thumbnail
import dev.yuuge7.gallery.ui.places.rememberInfoProgress
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Copies and look-alike shots, best one first. Nothing is removed unless the user picks photos and
 * confirms; even then they go to the trash (restorable for 30 days), through Android's own dialog.
 */
@Composable
fun DuplicatesScreen() {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val groups by container.library.duplicates.collectAsStateWithLifecycle()
    val progress = rememberInfoProgress()
    // Photos the user marked for the trash.
    var marked by rememberSelection()
    var confirm by remember { mutableStateOf<List<MediaItem>?>(null) }
    var menu by remember { mutableStateOf(false) }
    val dismissed by container.library.dismissedPairs.collectAsStateWithLifecycle()
    val list = groups

    // Drop marks of photos no longer shown (trashed, or their group dismissed).
    val shown = remember(list) { list.orEmpty().flatMap { g -> g.items.map { it.id } }.toHashSet() }
    val live = marked.filterTo(HashSet()) { it in shown }
    // Forget them too: a group that comes back later (regrouped after new photos) must not show
    // old picks as marked again.
    LaunchedEffect(shown) { if (list != null && live.size != marked.size) marked = live }
    BackHandler(enabled = live.isNotEmpty()) { marked = emptySet() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { appState.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text("Duplicates")
                        if (!list.isNullOrEmpty()) {
                            val save = list.sumOf { it.savings }
                            BarLabel(
                                "${list.size} ${if (list.size == 1) "group" else "groups"} · up to ${formatSize(save)} to free",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (!list.isNullOrEmpty() || dismissed > 0) {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More options") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (!list.isNullOrEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Select all but the best") },
                                        onClick = {
                                            menu = false
                                            marked = list.flatMap { g -> g.items.drop(1).filter { !it.isFavorite }.map { it.id } }.toSet()
                                        },
                                    )
                                }
                                if (dismissed > 0) {
                                    // Groups dismissed with "Not duplicates" can be brought back.
                                    DropdownMenuItem(text = { Text("Show dismissed groups again") }, onClick = {
                                        menu = false
                                        container.appScope.launch { container.library.clearNotDuplicates() }
                                    })
                                }
                                if (live.isNotEmpty()) {
                                    DropdownMenuItem(text = { Text("Clear selection") }, onClick = {
                                        menu = false
                                        marked = emptySet()
                                    })
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            if (live.isNotEmpty()) {
                val items = list.orEmpty().flatMap { it.items }.filter { it.id in live }
                SelectionBottomBar(
                    listOf(
                        BarAction(Icons.Outlined.Delete, "Move ${items.size} to trash (${formatSize(items.sumOf { it.size })})") {
                            confirm = items
                        },
                    )
                )
            }
        },
    ) { padding ->
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            list.isEmpty() -> Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Outlined.ContentCopy, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text(
                    if (progress != null) "Looking for duplicates…" else "No duplicates found",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (progress != null) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "Nothing is deleted unless you choose. Tap photos to pick the ones to remove; they go to the trash " +
                                "and can be restored for 30 days. Favorites are never picked for you.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                }
                items(list, key = { it.key }) { group ->
                    GroupCard(
                        group = group,
                        marked = live,
                        onToggle = { id -> marked = if (id in live) live - id else live + id },
                        onOpen = { item -> appState.openViewer(liveItems(container.media.media, group.items), group.items, item) },
                        onKeepBest = {
                            // Favorites are never picked for you (see the note above), like "Select all but the best".
                            val others = group.items.drop(1).filter { !it.isFavorite }.map { it.id }
                            marked = live - group.items.first().id + others
                        },
                        onNotDuplicates = {
                            marked = live - group.items.map { it.id }.toSet()
                            container.appScope.launch {
                                val added = container.library.notDuplicates(group)
                                actions.messageWithUndo("Won't show these together again") {
                                    container.appScope.launch { container.library.undoNotDuplicates(added) }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    confirm?.let { items ->
        // Every copy of a picture picked: say so, that is rarely meant.
        val picked = items.mapTo(HashSet()) { it.id }
        val wholeGroups = list.orEmpty().count { g -> g.items.all { it.id in picked } }
        ConfirmDialog(
            title = if (items.size == 1) "Move 1 item to trash?" else "Move ${items.size} items to trash?",
            text = buildString {
                append(if (items.size == 1) "It" else "They")
                append(" can be restored from Trash for 30 days.")
                if (wholeGroups > 0) {
                    append(" Careful: for ")
                    append(if (wholeGroups == 1) "one group" else "$wholeGroups groups")
                    append(" you picked every copy, so no copy of that picture would be left.")
                }
            },
            confirm = "Move to trash",
            onDismiss = { confirm = null },
            onConfirm = {
                confirm = null
                actions.trash(items) { marked = emptySet() }
            },
        )
    }
}

@Composable
private fun GroupCard(
    group: DuplicateGroup,
    marked: Set<Long>,
    onToggle: (Long) -> Unit,
    onOpen: (MediaItem) -> Unit,
    onKeepBest: () -> Unit,
    onNotDuplicates: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(group, locale) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            .format(Instant.ofEpochMilli(group.best.dateTaken).atZone(ZoneId.systemDefault()))
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Text(
                (if (group.exact) "Copies" else "Similar shots") + " · ${group.items.size} · $date",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(10.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(group.items, key = { it.id }) { item ->
                    DuplicateTile(
                        item = item,
                        best = item.id == group.best.id,
                        marked = item.id in marked,
                        onToggle = { onToggle(item.id) },
                        onOpen = { onOpen(item) },
                    )
                }
            }
            // At large font sizes the second button goes below the first.
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onKeepBest, modifier = Modifier.padding(start = 8.dp)) { Text("Keep best only") }
                TextButton(onClick = onNotDuplicates) { Text("Not duplicates") }
            }
        }
    }
}

@Composable
private fun DuplicateTile(item: MediaItem, best: Boolean, marked: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val red = MaterialTheme.colorScheme.error
    Column(Modifier.width(120.dp)) {
        Box(
            Modifier
                .size(120.dp)
                .clip(RoundedCornerShape(12.dp))
                .then(if (marked) Modifier.border(3.dp, red, RoundedCornerShape(12.dp)) else Modifier)
                .combinedClickable(onClick = onToggle, onLongClickLabel = "Open", onLongClick = onOpen)
                .semantics {
                    contentDescription = item.displayName
                    role = Role.Checkbox
                    toggleableState = ToggleableState(marked)
                    stateDescription = if (marked) "Picked for trash" else "Kept"
                }
        ) {
            Thumbnail(item, Modifier.fillMaxSize())
            if (marked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(if (marked) MaterialTheme.colorScheme.onError else OnPhotoScrim, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (marked) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = null,
                    tint = if (marked) red else Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
            if (best) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                ) {
                    Text(
                        "Best",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (item.isFavorite) {
                Icon(
                    Icons.Filled.Star, "Favorite", tint = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp).background(OnPhotoScrim, CircleShape).padding(2.dp).size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "${item.width}×${item.height} · ${formatSize(item.size)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            item.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            // The end tells copies apart ("…_edited.jpg"), so the cut goes in the middle.
            overflow = TextOverflow.MiddleEllipsis,
        )
    }
}
