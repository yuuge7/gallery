package dev.yuuge7.gallery.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.yuuge7.gallery.GalleryApp
import dev.yuuge7.gallery.MainActivity
import dev.yuuge7.gallery.R
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.Memories
import dev.yuuge7.gallery.ui.MediaAccess
import dev.yuuge7.gallery.ui.mediaAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Shared behavior of the photo widgets; each kind is its own provider so it has its own entry in the picker. */
abstract class PhotoWidgetProvider(private val kind: WidgetKind) : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // Widgets placed without the setup screen (it is optional for memories) get the default look.
        ids.forEach { id -> if (WidgetStore.get(context, id) == null && kind == WidgetKind.Memories) WidgetStore.put(context, id, WidgetConfig(kind)) }
        PhotoWidgets.refreshSoon(context)
        PhotoWidgets.schedule(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: android.os.Bundle) {
        PhotoWidgets.refreshSoon(context) // resized: draw at the new size
    }

    override fun onDeleted(context: Context, ids: IntArray) = WidgetStore.remove(context, ids)

    override fun onDisabled(context: Context) {
        if (PhotoWidgets.allIds(context).isEmpty()) PhotoWidgets.unschedule(context)
    }
}

class MemoriesWidgetProvider : PhotoWidgetProvider(WidgetKind.Memories)
class PeopleWidgetProvider : PhotoWidgetProvider(WidgetKind.People)
class AlbumWidgetProvider : PhotoWidgetProvider(WidgetKind.Album)

/** Redraws every widget: a new photo each half hour, and right after one is set up or resized. */
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        PhotoWidgets.drawAll(applicationContext)
        return Result.success()
    }
}

object PhotoWidgets {
    private const val TAG = "PhotoWidgets"
    const val EXTRA_OPEN_MEDIA = "dev.yuuge7.gallery.OPEN_MEDIA"

    /** How long each widget keeps one photo. */
    private const val ROTATE_MS = 30 * 60 * 1000L
    private const val MAX_PX = 720

    /** Photos tried per widget redraw when one can't be read. */
    private const val MAX_ATTEMPTS = 4

    fun providers(context: Context) = listOf(
        ComponentName(context, MemoriesWidgetProvider::class.java),
        ComponentName(context, PeopleWidgetProvider::class.java),
        ComponentName(context, AlbumWidgetProvider::class.java),
    )

    fun allIds(context: Context): List<Int> {
        val manager = AppWidgetManager.getInstance(context)
        return providers(context).flatMap { manager.getAppWidgetIds(it).toList() }
    }

    fun refreshSoon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "widget-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<WidgetRefreshWorker>().build()
        )
    }

    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "widget-periodic",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetRefreshWorker>(30, TimeUnit.MINUTES).build(),
        )
    }

    /** People widgets that showed [from] show [into] instead: the user merged the two. */
    fun personMerged(context: Context, from: Long, into: Long) {
        for (id in allIds(context)) {
            val config = WidgetStore.get(context, id) ?: continue
            if (config.kind != WidgetKind.People || from !in config.people) continue
            WidgetStore.put(context, id, config.copy(people = config.people.map { if (it == from) into else it }.distinct()))
        }
    }

    fun unschedule(context: Context) = WorkManager.getInstance(context).cancelUniqueWork("widget-periodic")

    /**
     * Redraws the widgets when photo access changed since they were last drawn: after access is
     * taken away they must stop showing photos (also on the lock screen) right away, not at the
     * next half-hour refresh; after it is given back they show photos again.
     */
    fun refreshIfAccessChanged(context: Context) {
        val prefs = context.getSharedPreferences(ACCESS_PREFS, Context.MODE_PRIVATE)
        val now = mediaAccess(context).name
        if (prefs.getString(KEY_ACCESS, null) == now) return
        prefs.edit { putString(KEY_ACCESS, now) }
        if (allIds(context).isNotEmpty()) refreshSoon(context)
    }

    private const val ACCESS_PREFS = "widget_access"
    private const val KEY_ACCESS = "access"

    suspend fun drawAll(context: Context) {
        val ids = allIds(context)
        if (ids.isEmpty()) {
            unschedule(context)
            return
        }
        ids.forEach { id ->
            try {
                draw(context, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Drawing widget $id failed", e)
            }
        }
    }

    /** What a widget shows now: the photo, a title and a line under it. */
    private data class Pick(val item: MediaItem, val title: String, val subtitle: String)

    private suspend fun draw(context: Context, id: Int) {
        val manager = AppWidgetManager.getInstance(context)
        val config = WidgetStore.get(context, id)
        if (config == null) {
            show(context, manager, id, null, null, "Tap to set up this widget", setup = true)
            return
        }
        if (mediaAccess(context) == MediaAccess.None) {
            show(context, manager, id, null, null, "Open Gallery to allow access to your photos")
            return
        }
        val source = config.source
        if (config.kind == WidgetKind.Album && source is MediaSource.UserAlbum && !albumExists(context, source.albumId)) {
            show(context, manager, id, null, null, "This album was deleted. Tap to choose another", setup = true)
            return
        }
        // A photo MediaStore still lists may be unreadable (gone, cloud-only): try a few others
        // before giving up, so one bad file doesn't blank the widget for half an hour.
        for (attempt in 0 until MAX_ATTEMPTS) {
            val pick = pick(context, id, config, attempt)
            if (pick == null) {
                if (attempt > 0) break
                val text = when (config.kind) {
                    WidgetKind.Memories -> "Your memories will show up here"
                    WidgetKind.People -> when {
                        !(context.applicationContext as GalleryApp).container.settings.settings.value.faceGrouping -> "Turn on \"Group similar faces\" in Gallery's settings"
                        !peopleShown(context, config) -> "The people you chose are hidden or gone. Tap to choose others"
                        config.photos.isNotEmpty() -> "The photos you picked are gone. Tap to pick others"
                        else -> "No photos of this person yet"
                    }
                    // A folder whose photos were all deleted or moved ends here too: offer another.
                    WidgetKind.Album -> "This album is empty. Tap to choose another"
                }
                val setup = (config.kind == WidgetKind.People && (config.photos.isNotEmpty() || !peopleShown(context, config))) ||
                    config.kind == WidgetKind.Album
                show(context, manager, id, null, null, text, setup = setup)
                return
            }
            val bitmap = render(context, manager, id, pick.item, config.shape) ?: continue
            show(context, manager, id, pick, bitmap, null, shape = config.shape)
            return
        }
        // Unreadable though MediaStore still lists it: say so, never a blank frame.
        show(context, manager, id, null, null, "Can't show this photo right now")
    }

    /** Whether any person a People widget shows is still there and not hidden. */
    private suspend fun peopleShown(context: Context, config: WidgetConfig): Boolean {
        val container = (context.applicationContext as GalleryApp).container
        val shown = runCatching { container.searchDb.faceDao().peopleRows() }.getOrNull() ?: return true
        return shown.any { !it.hidden && it.id in config.people }
    }

    private suspend fun albumExists(context: Context, albumId: Long): Boolean =
        (context.applicationContext as GalleryApp).container.library.dao.albums().any { it.id == albumId }

    private suspend fun pick(context: Context, widgetId: Int, config: WidgetConfig, attempt: Int = 0): Pick? {
        val container = (context.applicationContext as GalleryApp).container
        val all = withTimeoutOrNull(15_000) { container.timeline.filterNotNull().first() } ?: return null
        val zone = ZoneId.systemDefault()
        val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        fun date(item: MediaItem) = dateFormat.format(Instant.ofEpochMilli(item.dateTaken).atZone(zone))
        val slot = System.currentTimeMillis() / ROTATE_MS
        // Same photo for the whole slot; a later [attempt] (the first one couldn't be shown) takes another.
        val random = Random(slot * 7919 + widgetId)
        repeat(attempt) { random.nextInt() }
        fun <T> choose(list: List<T>): T = list[(random.nextInt(list.size) + attempt) % list.size]

        return when (config.kind) {
            WidgetKind.Memories -> {
                val memories = Memories.build(all, LocalDate.now(zone)).filter { it.key != "recent" }
                if (memories.isNotEmpty()) {
                    val memory = choose(memories)
                    val item = choose(memory.items)
                    Pick(item, memory.title, date(item))
                } else {
                    // No "on this day" yet: favorites, else any photo, so the widget is never blank.
                    val pool = all.filter { !it.isVideo && it.isFavorite }.ifEmpty { all.filter { !it.isVideo && !it.isScreenshot } }
                    if (pool.isEmpty()) null else choose(pool).let { Pick(it, if (it.isFavorite) "Favorites" else "From your library", date(it)) }
                }
            }
            WidgetKind.People -> {
                if (config.people.isEmpty()) return null
                // Face grouping switched off, or a chosen person hidden or gone (merged, reset): their
                // photos are no longer shown anywhere in the app, so not on the home screen either.
                if (!container.settings.settings.value.faceGrouping) return null
                val shownPeople = container.searchDb.faceDao().peopleRows().filter { !it.hidden }.mapTo(HashSet()) { it.id }
                val wanted = config.people.filterTo(HashSet()) { it in shownPeople }
                if (wanted.isEmpty()) return null
                val links = container.searchDb.faceDao().personMedia().filter { it.personId in wanted }
                val byMedia = links.groupBy({ it.mediaId }, { it.personId })
                val picked = config.photos.toSet()
                val pool = if (picked.isNotEmpty()) all.filter { it.id in picked }
                else all.filter { !it.isVideo && it.id in byMedia }
                if (pool.isEmpty()) return null
                val item = choose(pool)
                val names = withTimeoutOrNull(5_000) { container.people.loaded.filterNotNull().first() }.orEmpty().associate { it.id to it.name }
                // A picked photo whose face is no longer linked still gets the chosen people's names.
                val shown = byMedia[item.id] ?: wanted
                val title = shown.mapNotNull { names[it] }.distinct().joinToString(" & ").ifEmpty { "People" }
                Pick(item, title, date(item))
            }
            WidgetKind.Album -> {
                val source = config.source ?: return null
                val items = withTimeoutOrNull(10_000) { container.observe(source).filterNotNull().first() }.orEmpty()
                val pool = items.filter { !it.isVideo }.ifEmpty { items }
                if (pool.isEmpty()) return null
                val item = choose(pool)
                val title = (source as? MediaSource.UserAlbum)?.let { s ->
                    container.library.dao.albums().firstOrNull { it.id == s.albumId }?.name
                } ?: source.title
                Pick(item, title, date(item))
            }
        }
    }

    /** The widget's size on the home screen now, in dp. */
    private fun sizeDp(context: Context, manager: AppWidgetManager, id: Int): Size {
        val options = manager.getAppWidgetOptions(id)
        // The launcher shows a widget at min width × max height in portrait, max width × min height
        // in landscape.
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val wDp = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160,
        ).coerceAtLeast(60)
        val hDp = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 160,
        ).coerceAtLeast(60)
        return Size(wDp, hDp)
    }

    /** How wide and high a frame is in a widget of [w] by [h], centered in it. */
    internal fun frameSize(shape: WidgetShape, w: Int, h: Int): Pair<Int, Int> = when (shape) {
        WidgetShape.Rounded -> w to h
        // Down to the widget's bottom, where the caption goes.
        WidgetShape.Arch -> min(w, h) to h
        WidgetShape.Circle, WidgetShape.Flower -> min(w, h) to min(w, h)
    }

    /** The photo cropped to the widget's size and cut to its [shape]. */
    private fun render(context: Context, manager: AppWidgetManager, id: Int, item: MediaItem, shape: WidgetShape): Bitmap? {
        val density = context.resources.displayMetrics.density
        val widget = sizeDp(context, manager, id)
        val (wDp, hDp) = frameSize(shape, widget.width, widget.height)
        var w = (wDp * density).toInt()
        var h = (hDp * density).toInt()
        val scale = min(1f, MAX_PX.toFloat() / maxOf(w, h))
        w = (w * scale).toInt().coerceAtLeast(1)
        h = (h * scale).toInt().coerceAtLeast(1)
        val source = runCatching {
            context.contentResolver.loadThumbnail(item.uri, Size(maxOf(w, h), maxOf(w, h)), null)
        }.getOrNull() ?: return null
        val out = createBitmap(w, h)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawPath(shapePath(shape, w.toFloat(), h.toFloat(), 20 * density * scale), paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, centerCrop(source.width, source.height, w, h), Rect(0, 0, w, h), paint)
        source.recycle()
        if (hasCaption(shape)) {
            // Darken the bottom so the caption reads on any photo; drawn here, inside the frame,
            // so it never shows past the photo's corners. Full strength from above the caption
            // (its two lines and the space under them) down, or it wouldn't read on a white photo.
            val dp = density * scale
            val captionTop = h - (12 + 40 * context.resources.configuration.fontScale) * dp
            val fadeTop = captionTop - 24 * dp
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
            paint.shader = LinearGradient(0f, fadeTop, 0f, captionTop, 0x00000000, 0x99000000.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, fadeTop, w.toFloat(), h.toFloat(), paint)
        }
        return out
    }

    /** Words over the photo only where the frame leaves room for them. */
    private fun hasCaption(shape: WidgetShape) = shape == WidgetShape.Rounded || shape == WidgetShape.Arch

    private fun centerCrop(sw: Int, sh: Int, w: Int, h: Int): Rect {
        val target = w.toFloat() / h
        val have = sw.toFloat() / sh
        return if (have > target) {
            val cw = (sh * target).toInt()
            Rect((sw - cw) / 2, 0, (sw - cw) / 2 + cw, sh)
        } else {
            val ch = (sw / target).toInt()
            Rect(0, (sh - ch) / 2, sw, (sh - ch) / 2 + ch)
        }
    }

    fun shapePath(shape: WidgetShape, w: Float, h: Float, corner: Float): Path = Path().apply {
        when (shape) {
            WidgetShape.Rounded -> addRoundRect(RectF(0f, 0f, w, h), corner, corner, Path.Direction.CW)
            WidgetShape.Circle -> addOval(RectF(0f, 0f, w, h), Path.Direction.CW)
            WidgetShape.Arch -> {
                val r = w / 2
                moveTo(0f, h)
                lineTo(0f, r)
                arcTo(RectF(0f, 0f, w, w), 180f, 180f)
                lineTo(w, h - corner)
                quadTo(w, h, w - corner, h)
                lineTo(corner, h)
                quadTo(0f, h, 0f, h - corner)
                close()
            }
            WidgetShape.Flower -> {
                val cx = w / 2
                val cy = h / 2
                val r = min(w, h) / 2
                val steps = 240
                for (i in 0..steps) {
                    val t = 2 * PI * i / steps
                    val rr = r * (0.88 + 0.12 * cos(8 * t))
                    val x = (cx + rr * cos(t)).toFloat()
                    val y = (cy + rr * sin(t)).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
        }
    }

    private fun show(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        pick: Pick?,
        bitmap: Bitmap?,
        message: String?,
        setup: Boolean = false,
        shape: WidgetShape = WidgetShape.Rounded,
    ) {
        val views = RemoteViews(context.packageName, R.layout.widget_photo)
        if (pick != null && bitmap != null) {
            views.setImageViewBitmap(R.id.widget_image, bitmap)
            views.setViewVisibility(R.id.widget_image, View.VISIBLE)
            views.setViewVisibility(R.id.widget_message, View.GONE)
            views.setViewVisibility(R.id.widget_caption, if (hasCaption(shape)) View.VISIBLE else View.GONE)
            // A frame narrower than the widget is centered: the caption starts inside it.
            val density = context.resources.displayMetrics.density
            val widget = sizeDp(context, manager, id)
            val side = ((14 + (widget.width - frameSize(shape, widget.width, widget.height).first) / 2) * density).toInt()
            views.setViewPadding(R.id.widget_caption, side, (24 * density).toInt(), side, (12 * density).toInt())
            views.setTextViewText(R.id.widget_title, pick.title)
            views.setTextViewText(R.id.widget_subtitle, pick.subtitle)
            views.setContentDescription(R.id.widget_image, "${pick.title}, ${pick.subtitle}")
            views.setOnClickPendingIntent(R.id.widget_root, openIntent(context, id, pick.item.id))
        } else {
            views.setViewVisibility(R.id.widget_image, View.GONE)
            views.setViewVisibility(R.id.widget_caption, View.GONE)
            views.setViewVisibility(R.id.widget_message, View.VISIBLE)
            views.setTextViewText(R.id.widget_message, message ?: "")
            views.setOnClickPendingIntent(
                R.id.widget_root,
                if (setup) setupIntent(context, id) else openIntent(context, id, null),
            )
        }
        manager.updateAppWidget(id, views)
    }

    private fun openIntent(context: Context, widgetId: Int, mediaId: Long?): PendingIntent {
        // Reuses a running Gallery (MainActivity.onNewIntent) instead of clearing its task, which
        // would throw away whatever the user was doing there, such as an edit not saved yet.
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (mediaId != null) putExtra(EXTRA_OPEN_MEDIA, mediaId)
        }
        return PendingIntent.getActivity(context, widgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun setupIntent(context: Context, widgetId: Int): PendingIntent {
        val intent = Intent(context, WidgetConfigActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        }
        return PendingIntent.getActivity(context, 100_000 + widgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Which kind a widget is, from the provider it was placed with. */
    fun kindOf(context: Context, id: Int): WidgetKind? {
        val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id) ?: return null
        return when (info.provider.className) {
            MemoriesWidgetProvider::class.java.name -> WidgetKind.Memories
            PeopleWidgetProvider::class.java.name -> WidgetKind.People
            AlbumWidgetProvider::class.java.name -> WidgetKind.Album
            else -> null
        }
    }
}
