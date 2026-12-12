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
    /** Album widget: where its photos come from. */
    val source: MediaSource? = null,
) {
    fun encode(): String = listOf(
        kind.name,
        shape.name,
        when (kind) {
            WidgetKind.People -> people.joinToString(",")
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
                WidgetKind.People -> WidgetConfig(kind, shape, people = data.split(',').mapNotNull { it.toLongOrNull() })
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
