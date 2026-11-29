package dev.videosub.vi.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.LocalMotionEnabled
import kotlin.math.cos
import kotlin.math.sin

/**
 * The progress ring: one hairline track, one gradient arc with rounded ends, a soft glow of exactly
 * the same radius, and a small bright bead circling the track while work continues. The bead is the
 * point — during OCR the percentage can sit still for a minute, and a still ring would read as a
 * frozen app.
 */
@Composable
fun ProgressRing(
    progress: Float,
    modifier: Modifier = Modifier,
    diameter: Dp = 236.dp,
    stroke: Dp = 11.dp,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val colors = LocalAppColors.current
    val clamped = progress.coerceIn(0f, 1f)
    val motion = LocalMotionEnabled.current
    val transition = rememberInfiniteTransition(label = "ring")
    val spin by if (motion) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2600, easing = LinearEasing),
            ),
            label = "spin",
        )
    } else {
        remember { mutableFloatStateOf(126f) }
    }

    Box(modifier = modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val strokePx = stroke.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.width / 2f - inset

            drawCircle(
                color = colors.hairline,
                radius = radius,
                center = center,
                style = Stroke(width = strokePx),
            )

            if (clamped > 0.001f) {
                // The glow sits on the same circle as the track; anything wider reads as a second,
                // misregistered ring.
                drawArc(
                    color = colors.accent.copy(alpha = 0.16f),
                    startAngle = -90f,
                    sweepAngle = 360f * clamped,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx * 2.6f, cap = StrokeCap.Round),
                )
                drawArc(
                    brush = Brush.linearGradient(
                        colors = listOf(colors.accentWarm, colors.accent, colors.accentWarm),
                        start = Offset(0f, size.height),
                        end = Offset(size.width, 0f),
                    ),
                    startAngle = -90f,
                    sweepAngle = 360f * clamped,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }

            // The bead: a point of light travelling the track, so the screen breathes between progress
            // updates.
            val angle = Math.toRadians(spin.toDouble())
            val beadCenter = Offset(
                x = center.x + (radius * cos(angle)).toFloat(),
                y = center.y + (radius * sin(angle)).toFloat(),
            )
            drawCircle(
                color = colors.accent.copy(alpha = 0.20f),
                radius = strokePx * 1.5f,
                center = beadCenter,
            )
            drawCircle(
                color = colors.accent,
                radius = strokePx * 0.42f,
                center = beadCenter,
            )
        }
        content()
    }
}
