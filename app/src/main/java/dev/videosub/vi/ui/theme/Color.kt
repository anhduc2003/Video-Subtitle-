package dev.videosub.vi.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * The app's colour vocabulary. Material's [androidx.compose.material3.ColorScheme] is derived from it
 * so third-party components fall in line, but screens read these tokens directly: there are eight of
 * them and they mean one thing each, which is what keeps the app from looking like a demo.
 */
@Immutable
data class AppColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentWarm: Color,
    /** The accent as text: the same hue, dark enough to read on this theme's surfaces. */
    val accentInk: Color,
    val onAccent: Color,
    val success: Color,
    val danger: Color,
    val warning: Color,
    val videoBase: Color,
    /** The unfilled part of a progress ring: quieter than the track of any other control. */
    val track: Color,
    val scrim: Color,
    val isDark: Boolean,
) {
    /** The highlight-a-subtitle-line accent: amber into coral, low to the right. */
    val accentBrush: Brush
        get() = Brush.linearGradient(listOf(accent, accentWarm))

    val accentVertical: Brush
        get() = Brush.verticalGradient(listOf(accent, accentWarm))

    /** Quiet text that sits on a card, without turning into a second accent colour. */
    val accentSoft: Color
        get() = if (isDark) accent.copy(alpha = 0.16f) else accent.copy(alpha = 0.14f)
}

internal val DarkColors = AppColors(
    background = Color(0xFF0B0B0F),
    surface = Color(0xFF16161C),
    surfaceRaised = Color(0xFF1E1E26),
    hairline = Color(0xFF26262E),
    hairlineStrong = Color(0xFF3A3A46),
    textPrimary = Color(0xFFF6F4F1),
    textSecondary = Color(0xFFA3A3B0),
    textMuted = Color(0xFF7C7C8A),
    accent = Color(0xFFFFB84D),
    accentWarm = Color(0xFFFF6B4A),
    accentInk = Color(0xFFFFB84D),
    onAccent = Color(0xFF1B1004),
    success = Color(0xFF3DD6C4),
    danger = Color(0xFFFF6B5E),
    warning = Color(0xFFFFC15E),
    videoBase = Color(0xFF050508),
    track = Color(0xFF26262E),
    scrim = Color(0xCC07070A),
    isDark = true,
)

internal val LightColors = AppColors(
    background = Color(0xFFFBF6F0),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFFFFCF8),
    hairline = Color(0xFFEDE2D4),
    hairlineStrong = Color(0xFFC9B59D),
    textPrimary = Color(0xFF191310),
    textSecondary = Color(0xFF5E5449),
    textMuted = Color(0xFF7A6E61),
    accent = Color(0xFFFFB84D),
    accentWarm = Color(0xFFFF6B4A),
    accentInk = Color(0xFF9C4E06),
    onAccent = Color(0xFF1B1004),
    success = Color(0xFF0E9484),
    danger = Color(0xFFD3382A),
    warning = Color(0xFF9A6209),
    videoBase = Color(0xFF0A0A0E),
    track = Color(0xFFE7DACB),
    scrim = Color(0xB30F0B07),
    isDark = false,
)

val LocalAppColors = staticCompositionLocalOf { DarkColors }
