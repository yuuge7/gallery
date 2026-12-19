package dev.yuuge7.gallery.ui.settings

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.ui.semantics.Role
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
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.common.Thumbnail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen() {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val albums by container.media.albums.collectAsStateWithLifecycle()
    // Null until the library is first read: until then there are no folders to count yet.
    val libraryRead = container.media.media.collectAsStateWithLifecycle().value != null
    var themeDialog by remember { mutableStateOf(false) }
    var licensesDialog by remember { mutableStateOf(false) }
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
                    modifier = Modifier.clickable(role = Role.Button) { themeDialog = true },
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
                    supportingContent = { Text(if (libraryRead) "$shown of ${albums.size} folders shown" else "Reading folders…") },
                    trailingContent = {
                        Icon(
                            if (foldersOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (foldersOpen) "Collapse" else "Expand",
                        )
                    },
                    modifier = Modifier.clickable(onClickLabel = if (foldersOpen) "Collapse" else "Expand", role = Role.Button) { foldersOpen = !foldersOpen },
                )
            }
            if (foldersOpen) {
                items(albums, key = { it.bucketId }) { album ->
                    val visible = album.bucketId !in settings.hiddenBuckets
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(visible, role = Role.Switch) { on ->
                                scope.launch { container.settings.setBucketHidden(album.bucketId, !on) }
                            }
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
                        Switch(checked = visible, onCheckedChange = null)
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
                        // The workers read the setting first: start them once it is saved.
                        scope.launch {
                            if (container.settings.setLabelIndexing(true)) {
                                LabelIndexWorker.enqueue(context)
                                MediaInfoWorker.enqueue(context)
                            } else {
                                actions.message(SAVE_FAILED)
                            }
                        }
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
                        scope.launch {
                            if (container.settings.setFaceGrouping(true)) FaceIndexWorker.enqueue(context) else actions.message(SAVE_FAILED)
                        }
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
                        modifier = Modifier.clickable(role = Role.Button) { scope.launch { container.people.unhideAll() } },
                    )
                }
            }
            item {
                ListItem(
                    headlineContent = { Text("Reset face groups") },
                    supportingContent = { Text("Forget names and groups, then regroup faces from scratch") },
                    modifier = Modifier.clickable(role = Role.Button) { confirmReset = true },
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
                        Text(
                            "Face grouping: AdaFace IR-18 (Kim et al., 2022), trained on WebFace4M, weights from CVLFace. " +
                                "These weights follow the training data's terms: non-commercial research use only. " +
                                "Face detection, image labels and text recognition: ML Kit."
                        )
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
            item {
                ListItem(
                    headlineContent = { Text("Open-source licenses") },
                    supportingContent = { Text("The libraries Gallery is built with") },
                    modifier = Modifier.clickable(role = Role.Button) { licensesDialog = true },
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
                        "the labels and words found so far from this device."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    turningOff = null
                    // App scope: the deletion must finish even if Settings is left right away.
                    container.appScope.launch {
                        if (!turnOff(context, container, feature, delete = true)) actions.message(SAVE_FAILED)
                    }
                }) { Text("Turn off and delete") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { turningOff = null }) { Text("Cancel") }
                    TextButton(onClick = {
                        turningOff = null
                        container.appScope.launch {
                            if (!turnOff(context, container, feature, delete = false)) actions.message(SAVE_FAILED)
                        }
                    }) { Text("Turn off") }
                }
            },
        )
    }

    if (licensesDialog) {
        AlertDialog(
            onDismissRequest = { licensesDialog = false },
            title = { Text("Open-source licenses") },
            text = {
                LazyColumn {
                    items(LICENSES) { (name, license) ->
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(name, style = MaterialTheme.typography.titleSmall)
                            Text(license, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { licensesDialog = false }) { Text("Close") } },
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
                                .selectable(selected = settings.theme == mode, role = Role.RadioButton, onClick = {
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

private const val APACHE_2 = "Apache License 2.0 (apache.org/licenses/LICENSE-2.0)"

/** What Gallery ships, and under which terms. Keep in step with app/build.gradle.kts and assets/. */
private val LICENSES = listOf(
    "Android Jetpack: Compose, Material 3, Activity, Lifecycle, Room, WorkManager, DataStore, ExifInterface, Core" to APACHE_2,
    "Media3: ExoPlayer, Transformer, Effect, UI" to APACHE_2,
    "Kotlin standard library, kotlinx.coroutines, kotlinx.serialization" to APACHE_2,
    "Coil (image loading)" to APACHE_2,
    "LiteRT (on-device model runtime)" to APACHE_2,
    "ML Kit: face detection, image labeling, text recognition" to "ML Kit Terms of Service (developers.google.com/ml-kit/terms)",
    "AdaFace IR-18 face model, weights from CVLFace" to "Code: MIT License. Weights: WebFace260M terms, non-commercial research use only",
    "GeoNames cities15000 (place names)" to "Creative Commons Attribution 4.0 (CC BY 4.0), geonames.org",
)

private enum class Feature { Labels, Faces }

private const val SAVE_FAILED = "Couldn't save the setting. Nothing was changed; please try again."

/**
 * Turns an on-device indexing feature off: saves the setting, stops its worker and, when asked,
 * deletes what it stored (the workers check the setting before every write, so none lands after it).
 * False when the setting couldn't be saved: then nothing was changed.
 */
private suspend fun turnOff(context: Context, container: AppContainer, feature: Feature, delete: Boolean): Boolean {
    // Not saved (storage error): leave everything as it is rather than delete while still "on".
    if (feature == Feature.Faces) {
        if (!container.settings.setFaceGrouping(false)) return false
        FaceIndexWorker.cancel(context)
    } else {
        if (!container.settings.setLabelIndexing(false)) return false
        LabelIndexWorker.cancel(context)
    }
    if (!delete) return true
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
    return true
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
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    )
}
