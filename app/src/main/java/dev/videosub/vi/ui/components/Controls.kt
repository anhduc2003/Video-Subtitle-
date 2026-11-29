package dev.videosub.vi.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VMotion
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/** A soft top highlight, the way a physical button catches light. Cheap, and it sells the gradient. */
private fun Modifier.topSheen(alpha: Float): Modifier = drawBehind {
    drawRect(
        brush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = alpha), Color.Transparent),
            startY = 0f,
            endY = size.height * 0.5f,
        ),
        size = Size(size.width, size.height * 0.5f),
    )
}

/**
 * The one primary action per screen: a pill filled with the subtitle-highlight gradient. Pressing
 * scales it down on a spring, so the tap has weight before anything happens.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) VMotion.PRESS else 1f,
        animationSpec = VMotion.press(),
        label = "primary-press",
    )
    val contentColor = if (enabled) colors.onAccent else colors.textMuted

    Box(
        modifier = modifier
            .height(56.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(VShape.pill)
            .then(
                if (enabled) {
                    Modifier
                        .background(colors.accentBrush)
                        .topSheen(0.10f)
                } else {
                    Modifier
                        .background(colors.hairline)
                        .border(1.dp, colors.hairlineStrong, VShape.pill)
                },
            )
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.onAccent),
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(9.dp))
            }
            Text(text = text, style = VType.button, color = contentColor, maxLines = 1)
        }
    }
}

/** The second action of a pair: present, quiet, hairline. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) VMotion.PRESS else 1f,
        animationSpec = VMotion.press(),
        label = "secondary-press",
    )
    Box(
        modifier = modifier
            .height(56.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(VShape.pill)
            .background(colors.surface)
            .border(1.dp, colors.hairlineStrong, VShape.pill)
            .clickable(interactionSource = interaction, indication = ripple(color = colors.textPrimary), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text = text, style = VType.button, color = colors.textPrimary, maxLines = 1)
        }
    }
}

/** Tertiary action: a line of text that looks like a line of text. */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color? = null,
    horizontalPadding: Dp = 14.dp,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    val color = tint ?: colors.textSecondary
    Row(
        modifier = modifier
            .clip(VShape.pill)
            .clickable(interactionSource = interaction, indication = ripple(color = color), onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(text = text, style = VType.buttonSmall, color = color, maxLines = 1)
    }
}

/** Round icon button, used for back and for the one settings entry. */
@Composable
fun IconBubble(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
    size: Dp = 40.dp,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .then(if (filled) Modifier.background(colors.surface) else Modifier)
            .border(1.dp, colors.hairline, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.textPrimary, bounded = true),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = colors.textPrimary,
            modifier = Modifier.size(size * 0.46f),
        )
    }
}
