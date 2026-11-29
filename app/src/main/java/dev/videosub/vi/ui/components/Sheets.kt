package dev.videosub.vi.ui.components

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.LocalMotionEnabled
import dev.videosub.vi.ui.theme.VMotion
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * A bottom sheet drawn in the app's own layer rather than a platform dialog: it keeps the 28dp
 * corners, the spring, and the scrim exactly on brand, and it renders in a screenshot test.
 */
@Composable
fun BottomSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showClose: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalAppColors.current
    val motion = LocalMotionEnabled.current
    val backOwner = LocalOnBackPressedDispatcherOwner.current
    if (visible && backOwner != null) {
        BackHandler(onBack = onDismiss)
    }
    Box(modifier = modifier.fillMaxSize()) {
        if (visible && !motion) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(colors.scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .clip(VShape.sheet)
                    .background(colors.surfaceRaised)
                    .border(1.dp, colors.hairline, VShape.sheet)
                    .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            ) {
                SheetBody(
                    title = title,
                    subtitle = subtitle,
                    onDismiss = onDismiss,
                    showClose = showClose,
                    content = content,
                )
            }
            return@Box
        }
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(colors.scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(VMotion.glide()) { it } + fadeIn(tween(120)),
            exit = slideOutVertically(VMotion.settle()) { it } + fadeOut(tween(120)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(VShape.sheet)
                    .background(colors.surfaceRaised)
                    .border(1.dp, colors.hairline, VShape.sheet)
                    .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
            ) {
                SheetBody(
                    title = title,
                    subtitle = subtitle,
                    onDismiss = onDismiss,
                    showClose = showClose,
                    content = content,
                )
            }
        }
    }
}

/** One row of a sheet: title, why you would pick it, and whether it is the current choice. */
@Composable
fun OptionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    trailing: String? = null,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(VShape.innerBig)
            .background(
                if (selected) colors.accent.copy(alpha = 0.08f) else androidx.compose.ui.graphics.Color.Transparent,
            )
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.accent),
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = VType.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                color = if (enabled) colors.textPrimary else colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = VType.caption,
                    color = colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            Text(text = trailing, style = VType.caption, color = colors.textMuted, maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (selected) colors.accent else androidx.compose.ui.graphics.Color.Transparent)
                .border(1.5.dp, if (selected) colors.accent else colors.textMuted.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** A short paragraph of explanation inside a sheet or a card. */
@Composable
fun NoteText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = VType.caption,
        color = LocalAppColors.current.textMuted,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    )
}

/** Label + a row of options, the layout used for language and mask style. */
@Composable
fun LabeledBlock(
    label: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Eyebrow(text = label)
            trailing?.invoke()
        }
        Spacer(Modifier.height(9.dp))
        content()
    }
}

@Composable
private fun ColumnScope.SheetBody(
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    showClose: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalAppColors.current
    Box(
        Modifier
            .align(Alignment.CenterHorizontally)
            .padding(bottom = 14.dp)
            .size(width = 38.dp, height = 4.dp)
            .clip(VShape.pill)
            .background(colors.hairlineStrong),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = VType.title,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showClose) {
            Spacer(Modifier.width(8.dp))
            IconBubble(
                icon = Icons.Rounded.Close,
                contentDescription = null,
                onClick = onDismiss,
                filled = false,
                size = 32.dp,
            )
        }
    }
    if (subtitle != null) {
        Spacer(Modifier.height(4.dp))
        Text(text = subtitle, style = VType.caption, color = colors.textMuted)
    }
    Spacer(Modifier.height(12.dp))
    content()
}
