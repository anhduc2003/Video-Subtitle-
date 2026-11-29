package dev.videosub.vi.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring

/**
 * Springs, not fades: things have weight. Press is quick and stiff, panel movement is slower and
 * softly damped, and screens slide in on a spring so the app feels like one surface moving rather
 * than four pages being swapped.
 */
object VMotion {
    const val PRESS = 0.55f
    const val SWEEP_MS = 2400

    fun <T> press() = spring<T>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessHigh,
    )

    fun <T> settle() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> glide() = spring<T>(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessLow,
    )
}
