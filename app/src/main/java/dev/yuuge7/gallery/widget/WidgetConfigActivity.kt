package dev.yuuge7.gallery.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.ui.people.FaceAvatar
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.common.Thumbnail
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
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            GalleryTheme(settings.theme, settings.dynamicColor) {
                CompositionLocalProvider(LocalAppContainer provides container) {
                    ConfigScreen(kind, existing ?: WidgetConfig(kind), onCancel = { finish() }) { config ->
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

@Composable
private fun ConfigScreen(kind: WidgetKind, initial: WidgetConfig, onCancel: () -> Unit, onSave: (WidgetConfig) -> Unit) {
    val container = LocalAppContainer.current
    var shape by remember { mutableStateOf(initial.shape) }
    var people by remember { mutableStateOf(initial.people.toSet()) }
    var source by remember { mutableStateOf(initial.source) }
    val ready = when (kind) {
        WidgetKind.Memories -> true
        WidgetKind.People -> people.isNotEmpty()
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
                Button(onClick = { onSave(WidgetConfig(kind, shape, people.toList(), source)) }, enabled = ready) { Text("Save") }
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
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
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
            else "No people found yet. Gallery is still looking through your photos.",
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
                    .clickable(enabled = on || selected.size < MAX_PEOPLE) { onChange(if (on) selected - person.id else selected + person.id) }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FaceAvatar(person, 48.dp)
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(person.name ?: "Unnamed", style = MaterialTheme.typography.bodyLarge)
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
            .clickable(onClick = onClick)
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
