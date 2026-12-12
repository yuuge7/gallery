package dev.yuuge7.gallery.widget

import android.content.Context
import androidx.core.content.edit
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.RouteCodec

/** What a home-screen widget shows. */
enum class WidgetKind { Memories, People, Album }

/** The frame a widget's photo is cut to. */
enum class WidgetShape(val label: String) { Rounded("Rounded"), Circle("Circle"), Flower("Flower"), Arch("Arch") }

data class WidgetConfig(
    val kind: WidgetKind,
    val shape: WidgetShape = WidgetShape.Rounded,
    /** People widget: whose photos it shows. */
    val people: List<Long> = emptyList(),
    /** People widget: only these photos (media ids); empty means every photo of [people]. */
    val photos: List<Long> = emptyList(),
    /** Album widget: where its photos come from. */
    val source: MediaSource? = null,
) {
    fun encode(): String = listOf(
        kind.name,
        shape.name,
        when (kind) {
            // "1,2" or, with picked photos, "1,2;10,11,12". Older widgets have no ";" part.
            WidgetKind.People -> people.joinToString(",") + if (photos.isEmpty()) "" else ";" + photos.joinToString(",")
            WidgetKind.Album -> source?.let { RouteCodec.encode(Route.Album(it)) }.orEmpty()
            WidgetKind.Memories -> ""
        },
    ).joinToString("|")

    companion object {
        fun decode(value: String): WidgetConfig? = runCatching {
            val parts = value.split("|", limit = 3)
            val kind = WidgetKind.valueOf(parts[0])
            val shape = runCatching { WidgetShape.valueOf(parts[1]) }.getOrDefault(WidgetShape.Rounded)
            val data = parts.getOrElse(2) { "" }
            when (kind) {
                WidgetKind.Memories -> WidgetConfig(kind, shape)
                WidgetKind.People -> {
                    val (who, picked) = data.split(';', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    WidgetConfig(
                        kind,
                        shape,
                        people = who.split(',').mapNotNull { it.toLongOrNull() },
                        photos = picked.split(',').mapNotNull { it.toLongOrNull() },
                    )
                }
                WidgetKind.Album -> WidgetConfig(kind, shape, source = (RouteCodec.decode(data) as? Route.Album)?.source)
            }
        }.getOrNull()
    }
}

/** Widget settings, one entry per widget id, in the app's private preferences. */
object WidgetStore {
    private fun prefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    fun get(context: Context, id: Int): WidgetConfig? = prefs(context).getString("w$id", null)?.let(WidgetConfig::decode)

    fun put(context: Context, id: Int, config: WidgetConfig) = prefs(context).edit { putString("w$id", config.encode()) }

    fun remove(context: Context, ids: IntArray) = prefs(context).edit { ids.forEach { remove("w$it") } }
}
