package dev.yuuge7.gallery.ui.settings

import kotlinx.coroutines.sync.withLock
import dev.yuuge7.gallery.data.library.MediaInfoWorker
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.AppContainer
import dev.yuuge7.gallery.BuildConfig
import dev.yuuge7.gallery.data.ThemeMode
import dev.yuuge7.gallery.data.faces.FaceIndexWorker
import dev.yuuge7.gallery.data.search.LabelIndexWorker
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.common.Thumbnail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen() {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val albums by container.media.albums.collectAsStateWithLifecycle()
    var themeDialog by remember { mutableStateOf(false) }
    var foldersOpen by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var turningOff by remember { mutableStateOf<Feature?>(null) }
    val hiddenPeople by container.people.hiddenCount.collectAsStateWithLifecycle()
    var canManage by remember { mutableStateOf(MediaActions.canManageMedia(context)) }
    LifecycleResumeEffect(Unit) {
        canManage = MediaActions.canManageMedia(context)
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { appState.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                title = { Text("Settings") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        }
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item { Section("Appearance", divider = false) }
            item {
                ListItem(
                    headlineContent = { Text("Theme") },
                    supportingContent = { Text(settings.theme.label) },
                    modifier = Modifier.clickable { themeDialog = true },
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                item {
                    SwitchRow("Dynamic color", "Use colors from your wallpaper", settings.dynamicColor) {
                        scope.launch { container.settings.setDynamicColor(it) }
                    }
                }
            }

            item { Section("Photos") }
            item {
                SwitchRow("Memories", "Show memories at the top of Photos", settings.showMemories) {
                    scope.launch { container.settings.setShowMemories(it) }
                }
            }
            item {
                SwitchRow("Play motion photos", "Play the moment saved with a motion photo when you open it", settings.motionAutoplay) {
                    scope.launch { container.settings.setMotionAutoplay(it) }
                }
            }
            item {
                val shown = albums.count { it.bucketId !in settings.hiddenBuckets }
                ListItem(
                    headlineContent = { Text("Device folders in Photos") },
                    supportingContent = { Text("$shown of ${albums.size} folders shown") },
                    modifier = Modifier.clickable { foldersOpen = !foldersOpen },
                )
            }
            if (foldersOpen) {
                items(albums, key = { it.bucketId }) { album ->
                    val visible = album.bucketId !in settings.hiddenBuckets
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { scope.launch { container.settings.setBucketHidden(album.bucketId, visible) } }
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Thumbnail(album.cover, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)), fallbacks = album.fallbacks)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(album.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (album.count == 1) "1 item" else "${album.count} items",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = visible, onCheckedChange = {
                            scope.launch { container.settings.setBucketHidden(album.bucketId, !it) }
                        })
                    }
                }
            }

            item { Section("Search") }
            item {
                SwitchRow(
                    "Search by what's in photos",
                    "Recognize things like food, pets and beaches, and words in photos, with on-device models. Nothing leaves your phone.",
                    settings.labelIndexing,
                ) { on ->
                    if (on) {
                        scope.launch { container.settings.setLabelIndexing(true) }
                        LabelIndexWorker.enqueue(context)
                        MediaInfoWorker.enqueue(context)
                    } else {
                        turningOff = Feature.Labels
                    }
                }
            }

            item { Section("People") }
            item {
                SwitchRow(
                    "Group similar faces",
                    "Find faces in your photos and group them by person, with on-device models. Nothing leaves your phone.",
                    settings.faceGrouping,
                ) { on ->
                    if (on) {
                        scope.launch { container.settings.setFaceGrouping(true) }
                        FaceIndexWorker.enqueue(context)
                    } else {
                        turningOff = Feature.Faces
                    }
                }
            }
            if (hiddenPeople > 0) {
                item {
                    ListItem(
                        headlineContent = { Text("Show hidden people") },
                        supportingContent = { Text(if (hiddenPeople == 1) "1 person hidden" else "$hiddenPeople people hidden") },
                        modifier = Modifier.clickable { scope.launch { container.people.unhideAll() } },
                    )
                }
            }
            item {
                ListItem(
                    headlineContent = { Text("Reset face groups") },
                    supportingContent = { Text("Forget names and groups, then regroup faces from scratch") },
                    modifier = Modifier.clickable { confirmReset = true },
                )
            }

            item { Section("Deleting & editing") }
            item {
                val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                SwitchRow(
                    "Skip confirmation dialogs",
                    if (supported) "Let Gallery move to trash, delete, favorite and edit without Android asking every time"
                    else "Needs Android 12 or later",
                    canManage,
                    enabled = supported,
                ) {
                    // Media management is granted in system settings; this opens the page for it.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val pkg = "package:${context.packageName}".toUri()
                        // Some builds have no screen for this: fall back to the app's own settings page.
                        runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, pkg)) }
                            .recoverCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)) }
                    }
                }
            }

            item { Section("About") }
            item {
                ListItem(
                    headlineContent = { Text("Gallery ${BuildConfig.VERSION_NAME}") },
                    supportingContent = { Text("Works fully offline. No account, no cloud, no internet permission.") },
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("On-device models") },
                    supportingContent = {
                        Text("Face grouping: AdaFace IR-18 (Kim et al., 2022), trained on WebFace4M, weights from CVLFace. Face detection, image labels and text recognition: ML Kit.")
                    },
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("Place names") },
                    supportingContent = {
                        Text("Town names come from a list stored in the app: GeoNames (geonames.org), CC BY 4.0. Photo locations never leave your phone.")
                    },
                )
            }
        }
    }

    if (confirmReset) {
        ConfirmDialog(
            title = "Reset face groups?",
            text = "All people and their names will be removed, then faces are grouped again.",
            confirm = "Reset",
            onDismiss = { confirmReset = false },
            onConfirm = {
                confirmReset = false
                // App scope: leaving Settings mid-way must not leave people half regrouped.
                container.appScope.launch { container.people.reset() }
            },
        )
    }

    turningOff?.let { feature ->
        val faces = feature == Feature.Faces
        // Three answers: keep the data (turning it back on is instant), delete it, or cancel.
        AlertDialog(
            onDismissRequest = { turningOff = null },
            title = { Text(if (faces) "Turn off face grouping?" else "Turn off search by what's in photos?") },
            text = {
                Text(
                    if (faces) "People are hidden and no new faces are looked for. You can also delete the faces, " +
                        "people and names found so far from this device."
                    else "Things are hidden from search and no more photos are looked at. You can also delete " +
                        "the labels found so far from this device."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    turningOff = null
                    // App scope: the deletion must finish even if Settings is left right away.
                    container.appScope.launch { turnOff(context, container, feature, delete = true) }
                }) { Text("Turn off and delete") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { turningOff = null }) { Text("Cancel") }
                    TextButton(onClick = {
                        turningOff = null
                        container.appScope.launch { turnOff(context, container, feature, delete = false) }
                    }) { Text("Turn off") }
                }
            },
        )
    }

    if (themeDialog) {
        AlertDialog(
            onDismissRequest = { themeDialog = false },
            title = { Text("Theme") },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = settings.theme == mode, onClick = {
                                    themeDialog = false
                                    scope.launch { container.settings.setTheme(mode) }
                                })
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.theme == mode, onClick = null)
                            Spacer(Modifier.width(16.dp))
                            Text(mode.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { themeDialog = false }) { Text("Close") } },
        )
    }
}

private enum class Feature { Labels, Faces }

/**
 * Turns an on-device indexing feature off: saves the setting, stops its worker and, when asked,
 * deletes what it stored (the workers check the setting before every write, so none lands after it).
 */
private suspend fun turnOff(context: Context, container: AppContainer, feature: Feature, delete: Boolean) {
    // Not saved (storage error): leave everything as it is rather than delete while still "on".
    if (feature == Feature.Faces) {
        if (!container.settings.setFaceGrouping(false)) return
        FaceIndexWorker.cancel(context)
    } else {
        if (!container.settings.setLabelIndexing(false)) return
        LabelIndexWorker.cancel(context)
    }
    if (!delete) return
    // The workers check the setting under the same lock the deletion takes, so once the "off" is
    // visible to them, nothing they are still finishing can be written after the wipe.
    container.settings.settings.first { if (feature == Feature.Faces) !it.faceGrouping else !it.labelIndexing }
    if (feature == Feature.Faces) {
        container.people.deleteAll()
    } else {
        container.searchIndex.deleteAll()
        // Words read from photos go too; places and duplicate fingerprints are kept.
        MediaInfoWorker.writeLock.withLock { container.library.dao.clearText() }
    }
}

@Composable
private fun Section(title: String, divider: Boolean = true) {
    Column {
        if (divider) HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    )
}
