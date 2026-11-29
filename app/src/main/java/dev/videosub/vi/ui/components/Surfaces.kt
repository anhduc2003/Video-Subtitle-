package dev.videosub.vi.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/** Stroke a rounded rect with a gradient. Compose's own border only takes a solid colour. */
fun Modifier.gradientBorder(brush: Brush, width: Dp = 1.dp, radius: Dp = 24.dp): Modifier =
    drawWithContent {
        drawContent()
        val corner = CornerRadius(radius.toPx())
        val path = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = corner,
                ),
            )
        }
        drawPath(path = path, brush = brush, style = Stroke(width.toPx()))
    }

/** The standard surface: one step above the background, one hairline, 24dp corners. */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    color: Color? = null,
    bordered: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier
            .clip(VShape.card)
            .background(color ?: colors.surface)
            .then(if (bordered) Modifier.border(1.dp, colors.hairline, VShape.card) else Modifier)
            .padding(padding),
        content = content,
    )
}

/**
 * The pick-a-video card: the one element on the home screen allowed to glow. The border is the
 * accent gradient, and a warm wash sits behind the top half so the card reads as lit rather than
 * outlined.
 */
@Composable
fun GlowCard(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    shape: Shape = VShape.card,
    content: @Composable () -> Unit,
) {
    val colors = LocalAppColors.current
    Box(
        modifier = modifier
            .clip(shape)
            .background(colors.surface)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.accent.copy(alpha = 0.20f), Color.Transparent),
                        center = Offset(size.width * 0.85f, 0f),
                        radius = size.width * 0.95f,
                    ),
                    size = size,
                )
            }
            .gradientBorder(
                brush = Brush.linearGradient(
                    listOf(
                        colors.accent.copy(alpha = 0.85f),
                        colors.accentWarm.copy(alpha = 0.55f),
                        colors.hairlineStrong.copy(alpha = 0.9f),
                    ),
                ),
                width = 1.5.dp,
                radius = 24.dp,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.accent),
                onClick = onClick,
            ),
    ) {
        content()
    }
}

/** A hairline rule that respects the layout's own insets. */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color? = null) {
    val colors = LocalAppColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(color ?: colors.hairline),
    )
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = title, style = VType.titleSmall, color = LocalAppColors.current.textPrimary)
        trailing?.invoke()
    }
}

/** Eyebrow: the small tracked-out label that names a block without shouting. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    Text(
        text = text,
        style = VType.eyebrow,
        color = color ?: LocalAppColors.current.textMuted,
        modifier = modifier,
    )
}

/**
 * A status line with a dot: teal when the app is confident, amber when it wants a human. The dot is
 * the only place success and warning colours appear as a signal rather than as decoration.
 */
@Composable
fun StatusLine(
    text: String,
    modifier: Modifier = Modifier,
    tone: StatusTone = StatusTone.NEUTRAL,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalAppColors.current
    val dot = when (tone) {
        StatusTone.GOOD -> colors.success
        StatusTone.WARN -> colors.warning
        StatusTone.BAD -> colors.danger
        StatusTone.NEUTRAL -> colors.textMuted
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dot),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = VType.label,
            color = if (tone == StatusTone.NEUTRAL) colors.textSecondary else dot,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

enum class StatusTone { GOOD, WARN, BAD, NEUTRAL }

/** Metadata pill that sits on top of video: dark glass, never the theme's surface. */
@Composable
fun VideoMetaPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(VShape.pill)
            .background(Color.Black.copy(alpha = 0.55f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), VShape.pill)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(text = text, style = VType.caption, color = Color.White.copy(alpha = 0.92f), maxLines = 1)
    }
}

/** Key/value stat used in the result summary and the review metadata. */
@Composable
fun StatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier,
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        Text(text = label, style = VType.caption, color = colors.textMuted)
        Spacer(Modifier.height(3.dp))
        Text(text = value, style = VType.titleSmall, color = colors.textPrimary, maxLines = 1)
    }
}

/** Vertical rule between stats. */
@Composable
fun StatDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .width(1.dp)
            .height(28.dp)
            .background(LocalAppColors.current.hairline),
    )
}
