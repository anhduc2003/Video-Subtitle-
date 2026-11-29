package dev.videosub.vi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * The app's one theme. No dynamic colour: the palette is the product's identity, and a phone's
 * wallpaper should not repaint it. `darkTheme` is exposed so the screenshot tests can render both.
 */
@Composable
fun VideoSubViTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? android.app.Activity)?.window
            if (window != null) {
                runCatching {
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalAppColors provides colors) {
        MaterialTheme(
            colorScheme = colors.toMaterialScheme(),
            typography = MaterialTypography,
            shapes = MaterialShapes,
            content = content,
        )
    }
}

private fun AppColors.toMaterialScheme() = if (isDark) {
    darkColorScheme(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentSoft,
        onPrimaryContainer = accent,
        secondary = success,
        onSecondary = background,
        tertiary = accentWarm,
        background = background,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceRaised,
        onSurfaceVariant = textSecondary,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceRaised,
        surfaceContainerHighest = surfaceRaised,
        outline = hairlineStrong,
        outlineVariant = hairline,
        error = danger,
        onError = Color.White,
        scrim = Color(0xFF000000),
    )
} else {
    lightColorScheme(
        primary = accentWarm,
        onPrimary = Color.White,
        primaryContainer = accentSoft,
        onPrimaryContainer = Color(0xFF8A3A10),
        secondary = success,
        onSecondary = Color.White,
        tertiary = accent,
        background = background,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceRaised,
        onSurfaceVariant = textSecondary,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceRaised,
        surfaceContainerHighest = surfaceRaised,
        outline = hairlineStrong,
        outlineVariant = hairline,
        error = danger,
        onError = Color.White,
        scrim = Color(0xFF000000),
    )
}
