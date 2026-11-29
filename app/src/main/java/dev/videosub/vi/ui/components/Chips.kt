package dev.videosub.vi.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * A chip that is one of a set: source language, mask style. Selected chips get the accent, so the
 * current choice is visible without opening anything.
 */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dense: Boolean = false,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(if (dense) 32.dp else 36.dp)
            .clip(VShape.chip)
            .background(if (selected) colors.accentSoft else colors.surface)
            .border(
                width = 1.dp,
                color = if (selected) colors.accent.copy(alpha = 0.55f) else colors.hairline,
                shape = VShape.chip,
            )
            .clickable(interactionSource = interaction, indication = ripple(color = colors.accent), onClick = onClick)
            .padding(horizontal = if (dense) 6.dp else 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = when {
                dense && selected -> VType.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                dense -> VType.caption
                selected -> VType.buttonSmall
                else -> VType.label
            },
            color = if (selected) colors.accentInk else colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** A horizontally scrolling set of chips, clipped at the edge so it is obvious there is more. */
@Composable
fun ChipRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

/**
 * A still pill of facts: what the app does, what one stage of the pipeline cost. It has no action and
 * no selection, so it never looks tappable.
 */
@Composable
fun MetaPill(label: String, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    Box(
        modifier = modifier
            .clip(VShape.chip)
            .background(colors.surfaceRaised)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(text = label, style = VType.caption, color = colors.textSecondary, maxLines = 1)
    }
}

/**
 * A chip that opens a sheet: it shows the current value, because the value is the information the
 * person needs before they press the big button.
 */
@Composable
fun SelectorChip(
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(VShape.innerBig)
            .background(colors.surface)
            .border(1.dp, colors.hairline, VShape.innerBig)
            .clickable(interactionSource = interaction, indication = ripple(color = colors.accent), onClick = onClick)
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(VShape.chip)
                .background(colors.accent),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = value,
            style = VType.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        if (hint != null) {
            Text(
                text = hint,
                style = VType.caption,
                color = colors.textMuted,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(20.dp),
        )
    }
}
