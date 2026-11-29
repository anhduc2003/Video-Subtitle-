package dev.videosub.vi.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.ui.components.AppCard
import dev.videosub.vi.ui.components.Eyebrow
import dev.videosub.vi.ui.components.GlowCard
import dev.videosub.vi.ui.components.IconBubble
import dev.videosub.vi.ui.components.SecondaryButton
import dev.videosub.vi.ui.components.SectionHeader
import dev.videosub.vi.ui.model.CrashNotice
import dev.videosub.vi.ui.model.HomeData
import dev.videosub.vi.ui.model.RecentItem
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * The home screen: the product's name, one sentence of what it does, and one card you cannot miss.
 * Below it, what the app already made — because a person who has used it once should not have to
 * remember where the file went.
 */
@Composable
fun HomeScreen(
    data: HomeData,
    onPick: () -> Unit,
    onOpenRecent: (RecentItem) -> Unit,
    onSettings: () -> Unit,
    onShareCrashLog: (CrashNotice) -> Unit = {},
    onDismissCrashLog: (CrashNotice) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppMark(size = 34.dp)
            Spacer(Modifier.weight(1f))
            IconBubble(
                icon = Icons.Rounded.Tune,
                contentDescription = stringResource(R.string.home_settings),
                onClick = onSettings,
                filled = false,
            )
        }

        if (data.crash != null) {
            Spacer(Modifier.height(14.dp))
            CrashBanner(
                notice = data.crash,
                onShare = { onShareCrashLog(data.crash) },
                onDismiss = { onDismissCrashLog(data.crash) },
            )
        }

        Spacer(Modifier.height(24.dp))
        Eyebrow(text = stringResource(R.string.home_eyebrow))
        Spacer(Modifier.height(7.dp))
        Text(
            text = stringResource(R.string.app_name),
            style = VType.display,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(9.dp))
        Text(
            text = stringResource(R.string.home_tagline),
            style = VType.body,
            color = colors.textSecondary,
            modifier = Modifier.fillMaxWidth(0.96f),
        )

        Spacer(Modifier.height(22.dp))
        PickCard(onClick = onPick)

        Spacer(Modifier.height(26.dp))
        SectionHeader(title = stringResource(R.string.home_recent_title))
        Spacer(Modifier.height(12.dp))
        if (data.recents.isEmpty()) {
            EmptyRecents()
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                data.recents.take(3).forEach { item ->
                    RecentRow(item = item, onClick = { onOpenRecent(item) })
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .size(5.dp)
                    .clip(VShape.chip)
                    .background(colors.success),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = data.privacyNote,
                style = VType.caption,
                color = colors.textMuted,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(20.dp))
    }
}

/** The one big target: the title, the reason to press it, and the app's own subtitle-line motif. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickCard(onClick: () -> Unit) {
    val colors = LocalAppColors.current
    GlowCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.pick_cta),
                    style = VType.title,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = stringResource(R.string.pick_cta_hint),
                    style = VType.caption,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(14.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CapabilityChip(stringResource(R.string.home_capability_ocr))
                    CapabilityChip(stringResource(R.string.home_capability_offline))
                    CapabilityChip(stringResource(R.string.home_capability_sync))
                }
            }
            Spacer(Modifier.width(14.dp))
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(VShape.chip)
                    .background(colors.accentBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

/** A small pill that says what the app does, instead of an abstract graphic. */
@Composable
private fun CapabilityChip(label: String) {
    val colors = LocalAppColors.current
    Box(
        modifier = Modifier
            .clip(VShape.chip)
            .background(colors.surfaceRaised)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(text = label, style = VType.caption, color = colors.textSecondary, maxLines = 1)
    }
}

/** Two lines of caption, one highlighted: the product in one glyph. */
@Composable
fun SubtitleLines(width: Dp, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    Canvas(
        modifier
            .width(width)
            .height(18.dp),
    ) {
        val barHeight = 6.dp.toPx()
        drawRoundRect(
            brush = Brush.horizontalGradient(listOf(colors.accent, colors.accentWarm)),
            topLeft = Offset(0f, 0f),
            size = Size(size.width, barHeight),
            cornerRadius = CornerRadius(barHeight / 2f),
        )
        drawRoundRect(
            color = colors.accent.copy(alpha = 0.45f),
            topLeft = Offset(0f, size.height - barHeight),
            size = Size(size.width * 0.62f, barHeight),
            cornerRadius = CornerRadius(barHeight / 2f),
        )
    }
}

@Composable
private fun RecentRow(item: RecentItem, onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VShape.innerBig)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.textPrimary),
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 118.dp, height = 66.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceRaised),
        ) {
            if (item.thumbnail != null) {
                androidx.compose.foundation.Image(
                    bitmap = item.thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(listOf(Color(0xFF2A2730), Color(0xFF14131A))),
                        ),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(VShape.chip)
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(item.duration, style = VType.caption, color = Color.White)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = VType.body.copy(fontWeight = FontWeight.Medium),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = item.detail,
                style = VType.caption,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = stringResource(R.string.home_replay),
                    style = VType.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.textSecondary,
                )
            }
        }
        Spacer(Modifier.width(4.dp))
    }
}

/** Empty is a state, not an apology: it says what will appear here and what the app does to the file. */
@Composable
private fun EmptyRecents() {
    val colors = LocalAppColors.current
    AppCard(padding = 16.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(VShape.chip)
                    .background(colors.accent.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                SubtitleLines(width = 18.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.home_empty_title),
                    style = VType.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.home_empty_body),
                    style = VType.caption,
                    color = colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun CrashBanner(notice: CrashNotice, onShare: () -> Unit, onDismiss: () -> Unit) {
    val colors = LocalAppColors.current
    AppCard(color = colors.surface, padding = 13.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .size(7.dp)
                    .clip(VShape.chip)
                    .background(colors.danger),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.home_crash_title),
                    style = VType.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = notice.summary,
                    style = VType.caption,
                    color = colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                SecondaryButton(
                    text = stringResource(R.string.home_crash_share),
                    onClick = onShare,
                    compact = true,
                )
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(VShape.chip)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.close),
                    tint = colors.textMuted,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/** The mark: a subtitle line caught mid-highlight, on the accent gradient. */
@Composable
fun AppMark(size: Dp = 34.dp, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.30f))
            .background(colors.accentBrush),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val barHeight = this.size.height * 0.115f
            val gap = this.size.height * 0.16f
            val left = this.size.width * 0.24f
            val top = this.size.height * 0.5f - barHeight - gap / 2f
            drawRoundRect(
                color = Color(0xFF1B1004),
                topLeft = Offset(left, top),
                size = Size(this.size.width * 0.52f, barHeight),
                cornerRadius = CornerRadius(barHeight / 2f),
            )
            drawRoundRect(
                color = Color(0xFF1B1004).copy(alpha = 0.72f),
                topLeft = Offset(left, top + barHeight + gap),
                size = Size(this.size.width * 0.34f, barHeight),
                cornerRadius = CornerRadius(barHeight / 2f),
            )
        }
    }
}

/** Reading the file: the same ring as processing, without a percentage it does not have yet. */
@Composable
fun PreparingScreen(videoName: String?, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        dev.videosub.vi.ui.components.ProgressRing(
            progress = 0f,
            diameter = 132.dp,
            stroke = 6.dp,
        ) {
            AppMark(size = 44.dp)
        }
        Spacer(Modifier.height(26.dp))
        Text(
            text = stringResource(R.string.preparing_video),
            style = VType.title,
            color = colors.textPrimary,
        )
        if (videoName != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = videoName,
                style = VType.caption,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
