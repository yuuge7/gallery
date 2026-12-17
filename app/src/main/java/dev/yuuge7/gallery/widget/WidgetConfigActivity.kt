package dev.yuuge7.gallery.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.faces.PersonMedia
import dev.yuuge7.gallery.ui.people.FaceAvatar
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.RouteCodec
import dev.yuuge7.gallery.ui.common.Thumbnail
import dev.yuuge7.gallery.ui.people.NOBODY_YET
import dev.yuuge7.gallery.ui.theme.GalleryTheme

/** Sets up (or changes) a photo widget: whose photos or which album, and the frame shape. */
class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val id = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Backing out leaves no half-made widget on the home screen.
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        val kind = if (id == AppWidgetManager.INVALID_APPWIDGET_ID) null else PhotoWidgets.kindOf(this, id)
        if (kind == null) {
            finish()
            return
        }
        val container = (application as GalleryApp).container
        val existing = WidgetStore.get(this, id)?.takeIf { it.kind == kind }
        setContent {
            // Like the app itself: nothing until the saved theme is read, so it never flashes the default.
            val ready by container.settings.ready.collectAsStateWithLifecycle()
            if (!ready) return@setContent
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            GalleryTheme(settings.theme, settings.dynamicColor) {
                CompositionLocalProvider(LocalAppContainer provides container) {
                    ConfigScreen(kind, existing ?: WidgetConfig(kind), onCancel = { finish() }) { config ->
                        // Removed from the home screen while this was open: saving would leave an
                        // entry behind that a new widget reusing the id would pick up.
                        if (PhotoWidgets.kindOf(this, id) != kind) {
                            finish()
                            return@ConfigScreen
                        }
                        WidgetStore.put(this, id, config)
                        PhotoWidgets.refreshSoon(this)
                        PhotoWidgets.schedule(this)
                        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                        finish()
                    }
                }
            }
        }
    }
}

private const val MAX_PEOPLE = 10
private const val MAX_PHOTOS = 30
private const val PHOTO_COLUMNS = 4

/** Chosen ids (people or photos), kept across rotation and process death. */
private val IdSetSaver = Saver<MutableState<Set<Long>>, LongArray>(
    save = { it.value.toLongArray() },
    restore = { mutableStateOf(it.toSet()) },
)

/** The chosen album or folder, as the route string the app already saves. */
private val SourceSaver = Saver<MutableState<MediaSource?>, String>(
    save = { state -> state.value?.let { RouteCodec.encode(Route.Album(it)) }.orEmpty() },
    restore = { mutableStateOf((RouteCodec.decode(it) as? Route.Album)?.source) },
)

@Composable
private fun ConfigScreen(kind: WidgetKind, initial: WidgetConfig, onCancel: () -> Unit, onSave: (WidgetConfig) -> Unit) {
    val container = LocalAppContainer.current
    // Saveable: rotating the screen (or the system ending the process) must not lose the choices.
    var shape by rememberSaveable { mutableStateOf(initial.shape) }
    var people by rememberSaveable(saver = IdSetSaver) { mutableStateOf(initial.people.toSet()) }
    var source by rememberSaveable(saver = SourceSaver) { mutableStateOf(initial.source) }
    var onlyPicked by rememberSaveable { mutableStateOf(initial.photos.isNotEmpty()) }
    var photos by rememberSaveable(saver = IdSetSaver) { mutableStateOf(initial.photos.toSet()) }
    // Photos of the chosen people, newest first, to pick from.
    val media by container.media.media.collectAsStateWithLifecycle()
    val links by produceState<List<PersonMedia>?>(null, kind) {
        if (kind == WidgetKind.People) value = container.searchDb.faceDao().personMedia()
    }
    val candidates = remember(media, links, people) {
        val ids = links.orEmpty().filter { it.personId in people }.mapTo(HashSet()) { it.mediaId }
        media.orEmpty().filter { !it.isVideo && it.id in ids }
    }
    // A photo stays picked only while one of the chosen people is in it (until the lists load, keep all).
    val picked = if (links == null || media == null) photos else candidates.mapTo(HashSet()) { it.id }.let { ids -> photos.filterTo(HashSet()) { it in ids } }
    val ready = when (kind) {
        WidgetKind.Memories -> true
        // "Only photos I pick" saves once the lists are read: before that, picks of people just
        // unchecked would still be in [picked].
        WidgetKind.People -> people.isNotEmpty() && (!onlyPicked || (links != null && media != null && picked.isNotEmpty()))
        WidgetKind.Album -> source != null
    }
    Scaffold(
        topBar = {
            TopAppBar(title = {
                Text(
                    when (kind) {
                        WidgetKind.Memories -> "Memories widget"
                        WidgetKind.People -> "People widget"
                        WidgetKind.Album -> "Album widget"
                    }
                )
            })
        },
        bottomBar = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onCancel) { Text("Cancel") }
                Spacer(Modifier.size(8.dp))
                Button(
                    onClick = {
                        // Keep the picked photos in library order so the rotation is stable.
                        val order = candidates.map { it.id }.filter { it in picked }.ifEmpty { picked.toList() }
                        onSave(WidgetConfig(kind, shape, people.toList(), if (onlyPicked) order else emptyList(), source))
                    },
                    enabled = ready,
                ) { Text("Save") }
            }
        },
    ) { padding ->
        LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
            item {
                Text(
                    when (kind) {
                        WidgetKind.Memories -> "Shows photos from this day in past years, and favorites when there are none. A new photo every half hour."
                        WidgetKind.People -> "Shows photos of the people you choose (up to $MAX_PEOPLE). A new photo every half hour."
                        WidgetKind.Album -> "Shows photos from one album or folder. A new photo every half hour."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                SectionTitle("Frame")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WidgetShape.entries.forEach { s -> ShapeOption(s, s == shape) { shape = s } }
                }
            }
            when (kind) {
                WidgetKind.Memories -> Unit
                WidgetKind.People -> {
                    item { SectionTitle("People") }
                    item { PeopleList(people) { people = it } }
                    if (people.isNotEmpty()) {
                        item {
                            SectionTitle("Photos")
                            ChoiceRow("All their photos", !onlyPicked) { onlyPicked = false }
                            ChoiceRow("Only photos I pick", onlyPicked) { onlyPicked = true }
                        }
                        if (onlyPicked) {
                            item {
                                Text(
                                    when {
                                        links == null || media == null -> "Loading photos…"
                                        candidates.isEmpty() -> "No photos of them yet."
                                        else -> "${picked.size} of up to $MAX_PHOTOS picked. Tap photos to pick them; the widget shows only these."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                            items(candidates.chunked(PHOTO_COLUMNS), key = { "photos-" + it.first().id }) { row ->
                                PhotoRow(row, picked, canAdd = picked.size < MAX_PHOTOS) { id ->
                                    photos = if (id in picked) picked - id else picked + id
                                }
                            }
                        }
                    }
                }
                WidgetKind.Album -> {
                    item { SectionTitle("Album") }
                    item { AlbumList(source) { source = it } }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun ShapeOption(shape: WidgetShape, selected: Boolean, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)) {
        Box(
            Modifier
                .size(64.dp)
                .then(if (selected) Modifier.border(2.dp, color, RoundedCornerShape(12.dp)) else Modifier)
                .padding(8.dp)
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val path = PhotoWidgets.shapePath(shape, size.width, size.height, 10.dp.toPx()).asComposePath()
                drawPath(path, if (selected) color else outline)
            }
        }
        Text(shape.label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun PeopleList(selected: Set<Long>, onChange: (Set<Long>) -> Unit) {
    val container = LocalAppContainer.current
    val people by container.people.visible.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    if (people.isEmpty()) {
        Text(
            if (!settings.faceGrouping) "Turn on \"Group similar faces\" in Gallery's settings to choose people."
            else NOBODY_YET,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        return
    }
    Column {
        people.forEach { person ->
            val on = person.id in selected
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(on, enabled = on || selected.size < MAX_PEOPLE, role = Role.Checkbox) {
                        onChange(if (on) selected - person.id else selected + person.id)
                    }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FaceAvatar(person, 48.dp)
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(person.name ?: "Unnamed", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (person.photoCount == 1) "1 photo" else "${person.photoCount} photos",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Checkbox(checked = on, onCheckedChange = null, enabled = on || selected.size < MAX_PEOPLE)
            }
        }
    }
}

@Composable
private fun ChoiceRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.size(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun PhotoRow(row: List<MediaItem>, picked: Set<Long>, canAdd: Boolean, onToggle: (Long) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        row.forEach { item ->
            val on = item.id in picked
            Box(
                Modifier
                    .weight(1f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .toggleable(value = on, enabled = on || canAdd, role = Role.Checkbox) { onToggle(item.id) }
                    .semantics { contentDescription = item.displayName }
            ) {
                Thumbnail(item, Modifier.fillMaxSize().then(if (on) Modifier.padding(6.dp).clip(RoundedCornerShape(6.dp)) else Modifier))
                if (on) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(2.dp)
                            .background(MaterialTheme.colorScheme.surface, CircleShape),
                    )
                }
            }
        }
        repeat(PHOTO_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun AlbumList(selected: MediaSource?, onChange: (MediaSource) -> Unit) {
    val container = LocalAppContainer.current
    val userAlbums by container.library.albums.collectAsStateWithLifecycle()
    val folders by container.media.albums.collectAsStateWithLifecycle()
    val media by container.media.media.collectAsStateWithLifecycle()
    val favoriteCover = media.orEmpty().firstOrNull { it.isFavorite }
    Column {
        AlbumRow("Favorites", favoriteCover, selected == MediaSource.Favorites) { onChange(MediaSource.Favorites) }
        userAlbums.forEach { album ->
            val src = MediaSource.UserAlbum(album.id, album.name)
            AlbumRow(album.name, album.cover, (selected as? MediaSource.UserAlbum)?.albumId == album.id) { onChange(src) }
        }
        folders.forEach { folder ->
            val src = MediaSource.Folder(folder.bucketId, folder.name, folder.relativePath)
            AlbumRow(folder.name, folder.cover, (selected as? MediaSource.Folder)?.bucketId == folder.bucketId) { onChange(src) }
        }
    }
}

@Composable
private fun AlbumRow(title: String, cover: MediaItem?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (cover != null) Thumbnail(cover, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
        else Surface(Modifier.size(48.dp), shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {}
        Spacer(Modifier.size(16.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        RadioButton(selected = selected, onClick = null)
    }
}
