package dev.yuuge7.gallery.ui.editor

import android.app.ActivityManager
import android.content.ContentUris
import android.util.Log
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.decodeBitmap
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.common.BarLabel
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.viewer.ZoomState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.core.graphics.scale

private enum class Tool(val label: String, val icon: ImageVector) {
    Crop("Crop", Icons.Outlined.Crop),
    Adjust("Adjust", Icons.Outlined.Tune),
    Filters("Filters", Icons.Outlined.AutoAwesome),
}

private data class AspectOption(val label: String, val ratio: Float?)

internal val EditorColors = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    secondaryContainer = Color(0xFF004A77),
    onSecondaryContainer = Color(0xFFC2E7FF),
    background = Color.Black,
    surface = Color.Black,
    onSurface = Color(0xFFE3E3E3),
    onSurfaceVariant = Color(0xFFC4C7C5),
    surfaceContainerHigh = Color(0xFF282A2C),
    outline = Color(0xFF8E918F),
)

/** Photo editor: crop / rotate / flip, light and color adjustments, filters. Saves a copy. */
@Composable
fun EditorScreen(
    item: MediaItem,
    /** Edits made before Android ended the process (see [EditorDraft]); null for a fresh start. */
    draft: String? = null,
    /** The current edits, each time they change, for the app to keep if the process is ended. */
    onDraft: (String) -> Unit = {},
    onClose: (savedId: Long?) -> Unit,
) {
    val context = LocalContext.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val scope = rememberCoroutineScope()

    var base by remember { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(item.id) {
        base = withContext(Dispatchers.IO) { runCatching { decodeBitmap(context, item.uri, 2048) }.getOrNull() }
        if (base == null) loadFailed = true
    }

    val restored = remember { EditorDraft.decode(draft) }
    var params by remember { mutableStateOf(restored?.params ?: EditParams()) }
    var tool by remember { mutableStateOf(restored?.tool?.let { t -> Tool.entries.firstOrNull { it.name == t } } ?: Tool.Crop) }
    var selectedAdjust by remember { mutableStateOf(Adjust.Brightness) }
    var aspect by remember { mutableStateOf(restored?.aspect) }
    LaunchedEffect(params, tool, aspect) { onDraft(EditorDraft(params, tool.name, aspect).encode()) }
    var saving by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var comparing by remember { mutableStateOf(false) }

    val transformed = remember(base, params.quarterTurns, params.flip) {
        base?.let { EditOps.transform(it, params.quarterTurns, params.flip) }
    }
    // Only outside the crop tool: while a handle is dragged the crop changes every frame, and each
    // change would copy the whole photo (up to 2048 px, ~16 MB) just to throw it away.
    val shown = if (tool == Tool.Crop) {
        transformed
    } else {
        remember(transformed, params.crop) { transformed?.let { EditOps.crop(it, params.crop) } }
    }
    val matrix = remember(params) { ColorMatrix(EditOps.colorMatrix(params).array) }
    val imageAspect = transformed?.let { it.width.toFloat() / it.height } ?: 1f

    fun cancel() {
        if (params.isIdentity) onClose(null) else confirmDiscard = true
    }

    // While a copy is being written, leaving would only look like a discard: the file still appears.
    // Back is swallowed and Cancel disabled until the save is through.
    BackHandler { if (!saving) cancel() }

    fun save() {
        saving = true
        scope.launch {
            var reduced = false
            val uri = withContext(Dispatchers.IO) {
                try {
                    // Full resolution when memory allows; a 50 MP photo on a small heap is saved smaller.
                    // Bitmap pixels live in native memory, not the Java heap: what limits them is the
                    // RAM the system can still give before it starts killing apps. Use half of it.
                    val memory = ActivityManager.MemoryInfo()
                    context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
                    val free = ((memory.availMem - memory.threshold) / 2).coerceAtLeast(64L shl 20)
                    val side = EditOps.saveDecodeSide(item.displayWidth, item.displayHeight, free)
                    reduced = item.displayWidth > 0 && side < maxOf(item.displayWidth, item.displayHeight)
                    val out = EditOps.render(decodeBitmap(context, item.uri, side), params)
                    try {
                        container.media.saveEdited(item, out)
                    } finally {
                        out.recycle()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Includes OutOfMemoryError: a failed save is reported, never a crash.
                    Log.w("Editor", "Saving edit failed", e)
                    null
                }
            }
            saving = false
            if (uri != null) {
                actions.message(if (reduced) "Saved a copy at a lower resolution (not enough memory for full size)" else "Saved a copy")
                onClose(ContentUris.parseId(uri))
            } else {
                actions.message("Couldn't save the copy")
            }
        }
    }

    MaterialTheme(colorScheme = EditorColors) {
        Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { cancel() }, enabled = !saving) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { save() }, enabled = !params.isIdentity && !saving && base != null) {
                        if (saving) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        } else {
                            Text("Save copy")
                        }
                    }
                }

                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = shown
                    when {
                        loadFailed -> Text("Can't edit this photo", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        bmp == null -> CircularProgressIndicator()
                        else -> {
                            val density = LocalDensity.current
                            val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                            val fit = ZoomState.fitSize(
                                Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()),
                                bmp.width.toFloat() / bmp.height,
                            )
                            val vignette = params.value(Adjust.Vignette)
                            Box(
                                Modifier
                                    .size(with(density) { fit.width.toDp() }, with(density) { fit.height.toDp() })
                                    .then(
                                        if (tool != Tool.Crop) Modifier.pointerInput(Unit) {
                                            detectTapGestures(onPress = {
                                                comparing = true
                                                tryAwaitRelease()
                                                comparing = false
                                            })
                                        } else Modifier
                                    )
                            ) {
                                Image(
                                    bitmap = imageBitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillBounds,
                                    colorFilter = if (comparing) null else ColorFilter.colorMatrix(matrix),
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (vignette != 0f && !comparing) {
                                    Canvas(Modifier.fillMaxSize()) {
                                        val edge = if (vignette > 0) Color.Black.copy(alpha = vignette * 0.78f)
                                        else Color.White.copy(alpha = -vignette * 0.78f)
                                        drawRect(
                                            Brush.radialGradient(
                                                0f to Color.Transparent,
                                                0.55f to Color.Transparent,
                                                1f to edge,
                                                center = Offset(size.width / 2, size.height / 2),
                                                radius = max(size.width, size.height) * 0.75f,
                                            )
                                        )
                                    }
                                }
                                if (tool == Tool.Crop) {
                                    CropOverlay(
                                        crop = params.crop,
                                        ratio = aspect?.let { it / imageAspect },
                                        onChange = { params = params.copy(crop = it) },
                                    )
                                }
                            }
                        }
                    }
                }

                when (tool) {
                    Tool.Crop -> CropTools(
                        originalAspect = imageAspect,
                        aspect = aspect,
                        onAspect = { ratio ->
                            aspect = ratio
                            params = params.copy(crop = ratio?.let { CropMath.fit(it / imageAspect) } ?: Rect(0f, 0f, 1f, 1f))
                        },
                        onRotate = {
                            aspect = null
                            // With a mirror applied, a clockwise turn of the view is a counter-clockwise turn of the source.
                            params = params.copy(
                                quarterTurns = params.quarterTurns + if (params.flip) -1 else 1,
                                crop = CropMath.rotateClockwise(params.crop),
                            )
                        },
                        onFlip = { params = params.copy(flip = !params.flip, crop = CropMath.mirror(params.crop)) },
                        onReset = {
                            aspect = null
                            params = params.copy(quarterTurns = 0, flip = false, crop = Rect(0f, 0f, 1f, 1f))
                        },
                    )
                    Tool.Adjust -> AdjustTools(
                        params = params,
                        selected = selectedAdjust,
                        onSelect = { selectedAdjust = it },
                        onValue = { a, v -> params = params.copy(adjust = params.adjust + (a to v)) },
                    )
                    Tool.Filters -> FilterTools(
                        source = shown, // the cropped photo outside the crop tool
                        params = params,
                        onFilter = { params = params.copy(filter = it, filterStrength = 1f) },
                        onStrength = { params = params.copy(filterStrength = it) },
                    )
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    Tool.entries.forEach { t ->
                        val active = t == tool
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .selectable(active, role = Role.Tab) { tool = t }
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                    .padding(horizontal = 20.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    t.icon,
                                    contentDescription = null,
                                    tint = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            BarLabel(
                                t.label,
                                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (confirmDiscard) {
            ConfirmDialog(
                title = "Discard edits?",
                text = "Your changes to this photo won't be saved.",
                confirm = "Discard",
                onDismiss = { confirmDiscard = false },
                onConfirm = {
                    confirmDiscard = false
                    onClose(null)
                },
            )
        }
    }
}

@Composable
private fun CropTools(
    originalAspect: Float,
    aspect: Float?,
    onAspect: (Float?) -> Unit,
    onRotate: () -> Unit,
    onFlip: () -> Unit,
    onReset: () -> Unit,
) {
    val options = remember(originalAspect) {
        listOf(
            AspectOption("Free", null),
            AspectOption("Original", originalAspect),
            AspectOption("Square", 1f),
            AspectOption("4:3", 4f / 3),
            AspectOption("3:4", 3f / 4),
            AspectOption("16:9", 16f / 9),
            AspectOption("9:16", 9f / 16),
        ).distinctBy { it.ratio } // a 4:3 photo: "Original" and "4:3" are the same choice
    }
    Column(Modifier.fillMaxWidth()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(options, key = { it.label }) { option ->
                FilterChip(
                    selected = option.ratio == aspect,
                    onClick = { onAspect(option.ratio) },
                    label = { Text(option.label) },
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ToolButton(Icons.Outlined.Rotate90DegreesCw, "Rotate", onRotate)
            ToolButton(Icons.Outlined.Flip, "Flip", onFlip)
            TextButton(onClick = onReset) { Text("Reset") }
        }
    }
}

@Composable
private fun AdjustTools(
    params: EditParams,
    selected: Adjust,
    onSelect: (Adjust) -> Unit,
    onValue: (Adjust, Float) -> Unit,
) {
    val value = params.value(selected)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Slider(
                value = value,
                onValueChange = { onValue(selected, if (kotlin.math.abs(it) < 0.03f) 0f else it) },
                valueRange = -1f..1f,
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = selected.label
                        stateDescription = (value * 100).roundToInt().toString()
                    },
            )
            Text(
                (value * 100).roundToInt().toString(),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .width(48.dp)
                    .padding(start = 12.dp),
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(Adjust.entries, key = { it.name }) { a ->
                val active = a == selected
                val changed = params.value(a) != 0f
                Column(
                    Modifier
                        .width(72.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(active, role = Role.RadioButton) { onSelect(a) }
                        // The ring around a changed one says the same to the eye.
                        .semantics { if (changed) stateDescription = "${(params.value(a) * 100).roundToInt()}" }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                            .then(if (changed && !active) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(a.icon, contentDescription = null)
                    }
                    Spacer(Modifier.height(6.dp))
                    BarLabel(a.label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun FilterTools(
    source: Bitmap?,
    params: EditParams,
    onFilter: (Filter) -> Unit,
    onStrength: (Float) -> Unit,
) {
    val thumb = remember(source) {
        source?.let {
            val scale = 160f / max(it.width, it.height)
            it.scale((it.width * scale).roundToInt().coerceAtLeast(1), (it.height * scale).roundToInt().coerceAtLeast(1))
                .asImageBitmap()
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (params.filter != Filter.None) {
            Slider(
                value = params.filterStrength,
                onValueChange = onStrength,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .semantics { contentDescription = "${params.filter.label} strength" },
            )
        } else {
            Spacer(Modifier.height(48.dp))
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(Filter.entries, key = { it.name }) { f ->
                val active = f == params.filter
                val m = remember(f) { ColorMatrix(EditOps.colorMatrix(EditParams(filter = f)).array) }
                Column(
                    Modifier
                        .width(72.dp)
                        .selectable(active, role = Role.RadioButton) { onFilter(f) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(if (active) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                    ) {
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                colorFilter = ColorFilter.colorMatrix(m),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    BarLabel(
                        f.label,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

/** What the photo editor keeps across process death: the edits, the open tool and the crop ratio. */
internal data class EditorDraft(val params: EditParams, val tool: String, val aspect: Float?) {
    fun encode(): String = "${params.encode()}|$tool|${aspect ?: ""}"

    companion object {
        fun decode(value: String?): EditorDraft? {
            val parts = value?.split('|') ?: return null
            if (parts.size != 3) return null
            val params = EditParams.decode(parts[0]) ?: return null
            return EditorDraft(params, parts[1], parts[2].toFloatOrNull()?.takeIf { it > 0f && it.isFinite() })
        }
    }
}
