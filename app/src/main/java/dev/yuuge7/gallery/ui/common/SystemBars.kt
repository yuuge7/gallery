package dev.yuuge7.gallery.ui.common

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat

/** Light status and navigation bar icons while shown, for screens that are dark in every theme. */
@Composable
fun LightSystemBarIcons() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        if (window == null) return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val lightStatus = controller.isAppearanceLightStatusBars
        val lightNav = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        onDispose {
            controller.isAppearanceLightStatusBars = lightStatus
            controller.isAppearanceLightNavigationBars = lightNav
        }
    }
}

// White text and icons must stay readable over a white photo, so the fade to clear happens beyond them.
val BarShade = Color.Black.copy(alpha = 0.6f)
val TopBarScrim = Brush.verticalGradient(0f to BarShade, 0.75f to BarShade, 1f to Color.Transparent)
