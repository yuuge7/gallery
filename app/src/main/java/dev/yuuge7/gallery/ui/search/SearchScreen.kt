package dev.yuuge7.gallery.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.search.LabelIndexWorker
import dev.yuuge7.gallery.data.search.SearchMatcher
import dev.yuuge7.gallery.data.search.Thing
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.keepOpened
import dev.yuuge7.gallery.ui.common.BarLabel
import dev.yuuge7.gallery.ui.common.PruneSelection
import dev.yuuge7.gallery.ui.common.rememberSelection
import dev.yuuge7.gallery.ui.common.LibrarySelectionBar
import dev.yuuge7.gallery.ui.common.SelectionTopBar
import dev.yuuge7.gallery.ui.common.Thumbnail
import dev.yuuge7.gallery.ui.grid.Grouping
import dev.yuuge7.gallery.ui.grid.MediaGrid
import dev.yuuge7.gallery.ui.people.NOBODY_YET
import dev.yuuge7.gallery.ui.people.PeopleSection
import dev.yuuge7.gallery.ui.people.rememberFindingFaces
import dev.yuuge7.gallery.ui.places.rememberInfoProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

@Composable
fun SearchScreen(navBar: @Composable () -> Unit) {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val items by container.media.media.collectAsStateWithLifecycle()
    val labels by container.searchIndex.labelsById.collectAsStateWithLifecycle()
    val names by container.people.namesByMedia.collectAsStateWithLifecycle()
    val extra by container.library.searchTerms.collectAsStateWithLifecycle()
    val things by container.searchIndex.things.collectAsStateWithLifecycle()
    val indexed by container.searchIndex.indexedCount.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val query = appState.searchQuery
    var selection by rememberSelection()
    val gridState = rememberLazyGridState()
    // Month names follow the app's language; rebuilt when it changes (handled without recreating).
    val locale = LocalConfiguration.current.locales[0]
    val matcher = remember(locale) { SearchMatcher(locale = locale) }

    // Results also feed the viewer, so it can page through them.
    val results = remember { MutableStateFlow<List<MediaItem>?>(null) }
    val resultList by results.collectAsStateWithLifecycle()
    // The query [results] belong to: another query's results must not stay on screen meanwhile.
    var resultsFor by remember { mutableStateOf<String?>(null) }
    // No results ("No matches", or the query cleared) must not leave a selection behind.
    PruneSelection(if (query.isBlank()) emptyList() else resultList, selection) { selection = it }
    LaunchedEffect(query, items, labels, names, extra, matcher) {
        if (query.isBlank()) {
            results.value = null
            resultsFor = null
            return@LaunchedEffect
        }
        // Library not read yet: show it is working, not "No results" (this runs again once it is).
        val all = items ?: run {
            results.value = null
            return@LaunchedEffect
        }
        // A new query (not the library changing under the same one): working on it, not the old matches.
        if (resultsFor != query) results.value = null
        delay(150)
        results.value = withContext(Dispatchers.Default) {
            // People's names, places and words in photos count as labels of the photos they are in.
            val terms = if (names.isEmpty() && extra.isEmpty()) labels else (labels.keys + names.keys + extra.keys).associateWith {
                labels[it].orEmpty() + names[it].orEmpty() + extra[it].orEmpty()
            }
            matcher.search(all, query, terms)
        }
        resultsFor = query
    }

    val workInfos by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(LabelIndexWorker.WORK_NAME) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val running = workInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }
    // Waiting to start (battery low, another pass queued) counts too: more may still turn up.
    val stillReading = workInfos.any { !it.state.isFinished } || rememberInfoProgress() != null
    val done = running?.progress?.getInt(LabelIndexWorker.KEY_DONE, 0) ?: 0
    val total = running?.progress?.getInt(LabelIndexWorker.KEY_TOTAL, 0) ?: 0

    BackHandler(enabled = query.isNotEmpty() && selection.isEmpty()) { appState.searchQuery = "" }
    // Back first clears a selection, as on every other grid (declared after GalleryRoot's tab
    // handler, so it wins).
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (selection.isNotEmpty()) {
                SelectionTopBar(selection.size, onClear = { selection = emptySet() })
            } else {
                SearchField(
                    query = query,
                    onQueryChange = { appState.searchQuery = it },
                    onSearch = { focus.clearFocus() },
                )
            }
        },
        bottomBar = {
            if (selection.isEmpty()) navBar()
            else LibrarySelectionBar(resultList.orEmpty().filter { it.id in selection }) { selection = emptySet() }
        },
    ) { padding ->
        val list = resultList
        when {
            query.isBlank() -> SearchHome(
                padding = padding,
                things = things,
                indexing = running != null,
                progress = if (total > 0) done.toFloat() / total else null,
                indexedCount = indexed,
                labelingEnabled = settings.labelIndexing,
                faceGrouping = settings.faceGrouping,
                onQuery = {
                    appState.searchQuery = it
                    focus.clearFocus()
                },
            )

            // Searching a big library takes a moment: show it is working rather than a blank page.
            list == null -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            list.isEmpty() -> Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No results", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (stillReading) "Gallery is still looking through your photos, so more may turn up soon."
                    else "Try a month, a place, a folder, a file name or something in the photo.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            else -> MediaGrid(
                items = list,
                columns = 3,
                grouping = Grouping.Day,
                state = gridState,
                selection = selection,
                onSelectionChange = { selection = it },
                onOpen = {
                    // The search field keeps focus otherwise, and its keyboard covers the viewer's buttons.
                    focus.clearFocus()
                    appState.openViewer(keepOpened(results, container.media.media, list), list, it)
                },
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 8.dp),
            )
        }
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, onSearch: () -> Unit) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text("Search your photos") },
        leadingIcon = {
            if (query.isEmpty()) Icon(Icons.Outlined.Search, null)
            else IconButton(onClick = { onQueryChange("") }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Filled.Close, "Clear") }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun SearchHome(
    padding: PaddingValues,
    things: List<Thing>,
    indexing: Boolean,
    progress: Float?,
    indexedCount: Int,
    labelingEnabled: Boolean,
    faceGrouping: Boolean,
    onQuery: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            PeopleSection(
                title = "People",
                emptyHint = when {
                    !faceGrouping -> "Turn on \"Group similar faces\" in Settings to see people here."
                    rememberFindingFaces() -> "Gallery is finding faces on this device. People will show up here."
                    else -> NOBODY_YET
                },
            )
        }
        item {
            SectionTitle("Categories")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CategoryChip(Icons.Outlined.StarBorder, "Favorites", Modifier.weight(1f)) { onQuery("favorites") }
                    CategoryChip(Icons.Outlined.Videocam, "Videos", Modifier.weight(1f)) { onQuery("videos") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CategoryChip(Icons.Outlined.Screenshot, "Screenshots", Modifier.weight(1f)) { onQuery("screenshots") }
                    CategoryChip(Icons.Outlined.CameraAlt, "Camera", Modifier.weight(1f)) { onQuery("camera") }
                }
            }
        }
        item {
            SectionTitle("Things")
            when {
                things.isNotEmpty() -> LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(things, key = { it.label }) { thing -> ThingTile(thing) { onQuery(thing.label) } }
                }
                !labelingEnabled -> Hint("Turn on \"Search by what's in photos\" in Settings to find things like dogs, food or beaches.")
                indexing -> Hint("Gallery is looking through your photos on this device. Things will appear here soon.")
                else -> Hint("Nothing recognized yet. New photos are looked at automatically.")
            }
            if (labelingEnabled && indexing) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        "Analyzing photos on this device… ($indexedCount done)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        item {
            SectionTitle("Try searching for")
            Column(Modifier.padding(horizontal = 16.dp)) {
                listOf(
                    "A month, like \"june\"", "A year, like \"2023\"", "A town, like \"Paris\"",
                    "Words in a photo, like \"receipt\"", "A folder name", "A file name",
                ).forEach {
                    Text("• $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun CategoryChip(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.heightIn(min = 56.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            BarLabel(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun ThingTile(thing: Thing, onClick: () -> Unit) {
    Column(
        Modifier
            .width(96.dp)
            .clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Thumbnail(
            thing.cover,
            Modifier
                .size(96.dp)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp)),
        )
        Spacer(Modifier.height(6.dp))
        Text(thing.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
