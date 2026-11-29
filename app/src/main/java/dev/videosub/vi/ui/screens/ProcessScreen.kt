package dev.videosub.vi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.ui.components.AppCard
import dev.videosub.vi.ui.components.Eyebrow
import dev.videosub.vi.ui.components.Hairline
import dev.videosub.vi.ui.components.ProgressRing
import dev.videosub.vi.ui.components.SecondaryButton
import dev.videosub.vi.ui.model.ProcessingData
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * The screen that has to feel alive: the ring keeps turning while the percentage waits, the current
 * stage is named under it in words, and the checklist ticks itself off so a nine-minute export does
 * not look like a frozen phone.
 */
@Composable
fun ProcessScreen(
    data: ProcessingData,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Eyebrow(text = stringResource(R.string.processing_eyebrow))
                Spacer(Modifier.height(4.dp))
                Text(
                    text = data.videoName,
                    style = VType.body,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = data.elapsed,
                style = VType.caption,
                color = colors.textMuted,
                modifier = Modifier.padding(top = 1.dp),
            )
        }

        Spacer(Modifier.weight(0.6f))
        ProgressRing(progress = data.percent / 100f, diameter = 216.dp, stroke = 12.dp) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = data.percent.toString(),
                        style = VType.numeral,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "%",
                        style = VType.title,
                        color = colors.textMuted,
                        modifier = Modifier.padding(bottom = 9.dp, start = 1.dp),
                    )
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    text = if (data.cueTotal > 0) {
                        stringResource(R.string.processing_cues, data.cueRead, data.cueTotal)
                    } else {
                        stringResource(R.string.processing_estimating)
                    },
                    style = VType.label,
                    color = colors.textSecondary,
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = data.stageTitle,
            style = VType.title,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (data.remaining != null) {
            Spacer(Modifier.height(5.dp))
            Text(
                text = data.remaining,
                style = VType.caption,
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.weight(0.8f))
        AppCard(padding = 4.dp) {
            data.steps.forEachIndexed { index, step ->
                StepRow(label = step, index = index, activeIndex = data.stageIndex)
                if (index != data.steps.lastIndex) {
                    Hairline(modifier = Modifier.padding(horizontal = 14.dp))
                }
            }
        }

        Spacer(Modifier.weight(0.55f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.processing_note),
                style = VType.caption,
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(12.dp))
        SecondaryButton(
            text = stringResource(R.string.cancel),
            onClick = onCancel,
            modifier = Modifier.width(148.dp),
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun StepRow(label: String, index: Int, activeIndex: Int) {
    val colors = LocalAppColors.current
    val done = index < activeIndex
    val active = index == activeIndex
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            when {
                done -> Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(VShape.chip)
                        .background(colors.success.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = colors.success,
                        modifier = Modifier.size(13.dp),
                    )
                }
                active -> Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(VShape.chip)
                        .background(colors.accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(VShape.chip)
                            .background(colors.accent),
                    )
                }
                else -> Box(
                    Modifier
                        .size(14.dp)
                        .clip(VShape.chip)
                        .border(1.5.dp, colors.hairlineStrong, VShape.chip),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = VType.body.copy(
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            ),
            color = when {
                active -> colors.textPrimary
                done -> colors.textSecondary
                else -> colors.textMuted
            },
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = when {
                active -> stringResource(R.string.processing_step_active)
                done -> stringResource(R.string.processing_step_done)
                else -> ""
            },
            style = VType.caption,
            color = if (done) colors.textMuted else colors.accentInk,
        )
    }
}
