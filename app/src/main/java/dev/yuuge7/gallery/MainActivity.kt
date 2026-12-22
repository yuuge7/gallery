package dev.yuuge7.gallery

import dev.yuuge7.gallery.widget.PhotoWidgets
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.ThemeMode
import dev.yuuge7.gallery.ui.GalleryRoot
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.theme.GalleryTheme

/**
 * A widget tap (or the camera's thumbnail button) asking to show [mediaId]; [token] tells one tap
 * from the next. [review]: from the camera, so closing the viewer goes back to it.
 */
data class OpenRequest(val mediaId: Long, val token: Long, val review: Boolean = false)

/** The library: launcher entry point. Photos other apps ask to show open in [ExternalViewerActivity]. */
class MainActivity : ComponentActivity() {
    private val openRequest = mutableStateOf<OpenRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A tap on a photo widget opens that photo (only on a fresh start, not after a rotation).
        if (savedInstanceState == null) openRequest.value = openRequestOf(intent)
        setGalleryContent(external = null, openRequest = openRequest)
    }

    /** A widget tapped while Gallery runs: show the photo without restarting what is open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRequestOf(intent)?.let { openRequest.value = it }
    }

    private fun openRequestOf(intent: Intent?): OpenRequest? =
        intent?.getLongExtra(PhotoWidgets.EXTRA_OPEN_MEDIA, -1L)?.takeIf { it > 0 }
            ?.let { OpenRequest(it, SystemClock.elapsedRealtimeNanos(), review = intent.getBooleanExtra(EXTRA_REVIEW, false)) }

    companion object {
        private const val EXTRA_REVIEW = "dev.yuuge7.gallery.REVIEW"

        /** Opens library item [mediaId] for the camera's thumbnail button (see ExternalViewerActivity). */
        fun reviewIntent(context: Context, mediaId: Long): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(PhotoWidgets.EXTRA_OPEN_MEDIA, mediaId)
                .putExtra(EXTRA_REVIEW, true)
    }
}

/**
 * Shared by both activities: theme, system bars and the app's root UI. [locked]: a camera's shot
 * shown above the lock screen, read-only.
 */
internal fun ComponentActivity.setGalleryContent(
    external: MediaItem?,
    openRequest: State<OpenRequest?>? = null,
    locked: Boolean = false,
) {
    val container = (application as GalleryApp).container
    // Until the settings are read the content draws nothing: hold the first frame instead, so the
    // launch screen (app icon) stays up rather than giving way to an empty window.
    if (!container.settings.ready.value) {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!container.settings.ready.value) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }
    setContent {
        // Draw nothing until the saved settings are read, so the theme and hidden folders
        // never flash their defaults. DataStore answers within a few milliseconds.
        val ready by container.settings.ready.collectAsStateWithLifecycle()
        if (!ready) return@setContent
        val settings by container.settings.settings.collectAsStateWithLifecycle()
        val dark = when (settings.theme) {
            ThemeMode.System -> isSystemInDarkTheme()
            ThemeMode.Light -> false
            ThemeMode.Dark -> true
        }
        // Status bar icons follow the app theme, not only the system one.
        DisposableEffect(dark) {
            val transparent = Color.Transparent.toArgb()
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
                navigationBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
            )
            onDispose { }
        }
        GalleryTheme(settings.theme, settings.dynamicColor) {
            CompositionLocalProvider(LocalAppContainer provides container) {
                GalleryRoot(external, onExternalClose = { finish() }, openRequest = openRequest?.value, locked = locked)
            }
        }
    }
}
