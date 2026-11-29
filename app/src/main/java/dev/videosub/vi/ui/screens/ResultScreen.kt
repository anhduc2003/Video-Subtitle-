package dev.videosub.vi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.videosub.vi.R
import dev.videosub.vi.ui.components.AppCard
import dev.videosub.vi.ui.components.BottomSheet
import dev.videosub.vi.ui.components.Eyebrow
import dev.videosub.vi.ui.components.Hairline
import dev.videosub.vi.ui.components.MetaPill
import dev.videosub.vi.ui.components.CompareFrame
import dev.videosub.vi.ui.components.PrimaryButton
import dev.videosub.vi.ui.components.QuietButton
import dev.videosub.vi.ui.components.SecondaryButton
import dev.videosub.vi.ui.components.StatCell
import dev.videosub.vi.ui.components.StatDivider
import dev.videosub.vi.ui.model.ResultData
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * The payoff. The result is shown as a comparison you can drag, not as a filename: the question on
 * this screen is "did it work?", and the answer has to be one finger away.
 */
@Composable
fun ResultScreen(
    data: ResultData,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onExportSrt: () -> Unit,
    onRetry: () -> Unit,
    onStartOver: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectCue: (Int) -> Unit = {},
    showLog: Boolean = false,
) {
    var fraction by remember { mutableFloatStateOf(0f) }
    var holding by remember { mutableStateOf(false) }
    var logOpen by remember(showLog) { mutableStateOf(showLog) }
    val colors = LocalAppColors.current

    Box(modifier = modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The compare frame keeps the video's own shape: cropping it would cut the very
            // subtitle line the screen exists to show.
            val ratio = data.aspectRatio.coerceIn(0.42f, 2.2f)
            val maxFrameHeight = (maxHeight * 0.46f).coerceIn(200.dp, 372.dp)
            val frameWidth: androidx.compose.ui.unit.Dp
            val frameHeight: androidx.compose.ui.unit.Dp
            if (maxWidth / ratio <= maxFrameHeight) {
                frameWidth = maxWidth
                frameHeight = maxWidth / ratio
            } else {
                frameHeight = maxFrameHeight
                frameWidth = maxFrameHeight * ratio
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(10.dp))
                if (data.failure == null) {
                    ResultHeader(
                        icon = Icons.Rounded.Check,
                        tint = colors.success,
                        title = stringResource(R.string.result_title),
                        subtitle = data.videoName,
                    )
                } else {
                    ResultHeader(
                        icon = Icons.Rounded.WarningAmber,
                        tint = colors.danger,
                        title = data.failure.title,
                        subtitle = data.videoName,
                    )
                }

                Spacer(Modifier.height(14.dp))
                if (data.failure == null) {
                    CompareFrame(
                        fraction = if (holding) 1f else fraction,
                        onFractionChange = { fraction = it },
                        onHoldChange = { holding = it },
                        modifier = Modifier
                            .width(frameWidth)
                            .height(frameHeight)
                            .align(Alignment.CenterHorizontally),
                        before = { StillImage(data.before) },
                        after = { StillImage(data.after) },
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Compare,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.result_hold_hint),
                            style = VType.caption,
                            color = colors.textMuted,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    AppCard(padding = 0.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatCell(
                                label = stringResource(R.string.stat_size),
                                value = data.size,
                                modifier = Modifier.weight(1f),
                            )
                            StatDivider()
                            StatCell(
                                label = stringResource(R.string.stat_duration),
                                value = data.duration,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 14.dp),
                            )
                            StatDivider()
                            StatCell(
                                label = stringResource(R.string.stat_cues),
                                value = data.cueCount.toString(),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 14.dp),
                            )
                        }
                    }
                    if (data.timings.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            data.timings.forEach { timing ->
                                MetaPill("${timing.label} ${timing.value}")
                            }
                        }
                    }
                    if (data.ocrEngine != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.result_engine, data.ocrEngine),
                            style = VType.caption,
                            color = colors.textMuted,
                        )
                    }
                } else {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Column {
                            FailurePanel(data = data, onOpenLog = { logOpen = true })
                        }
                    }
                }

                if (data.failure == null && data.savedLabel != null) {
                    Spacer(Modifier.height(11.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(VShape.chip)
                                .background(colors.success),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = data.savedLabel,
                            style = VType.caption,
                            color = colors.success,
                        )
                    }
                }
                if (data.failure == null && data.cues.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Eyebrow(text = stringResource(R.string.cue_list_title))
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = stringResource(R.string.cue_list_count, data.cueCount),
                            style = VType.caption,
                            color = colors.textMuted,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    CueList(
                        cues = data.cues,
                        selected = data.selectedCue,
                        onSelect = onSelectCue,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.height(10.dp))
                } else if (data.failure == null) {
                    Spacer(Modifier.weight(1f))
                }
                if (data.failure == null) {
                    Row(Modifier.fillMaxWidth()) {
                        PrimaryButton(
                            text = data.primaryLabel,
                            onClick = onSave,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(10.dp))
                        SecondaryButton(
                            text = stringResource(R.string.share),
                            onClick = onShare,
                            icon = Icons.Rounded.Share,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        QuietButton(
                            text = stringResource(R.string.export_srt),
                            onClick = onExportSrt,
                            icon = Icons.Rounded.FileDownload,
                        )
                        Box(
                            Modifier
                                .size(3.dp)
                                .clip(VShape.chip)
                                .background(colors.hairlineStrong),
                        )
                        QuietButton(
                            text = stringResource(R.string.result_again),
                            onClick = onStartOver,
                            icon = Icons.Rounded.Refresh,
                        )
                    }
                } else {
                    PrimaryButton(
                        text = stringResource(R.string.try_again),
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton(
                        text = stringResource(R.string.change_video),
                        onClick = onStartOver,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(14.dp))
            }
        }

        BottomSheet(
            visible = logOpen,
            onDismiss = { logOpen = false },
            title = stringResource(R.string.log_title),
            subtitle = stringResource(R.string.log_subtitle),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .clip(VShape.inner)
                    .background(if (colors.isDark) Color(0xFF0B0B0F) else Color(0xFFF6F1EA))
                    .border(1.dp, colors.hairline, VShape.inner)
                    .padding(12.dp),
            ) {
                Text(
                    text = data.failure?.log.orEmpty().ifBlank { stringResource(R.string.log_empty) },
                    style = VType.caption.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 17.sp,
                        fontSize = 11.sp,
                    ),
                    color = colors.textSecondary,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * Every translated line, with the moment it appears. Tapping one moves the frame above to that
 * moment: it is how a person checks the translation without watching the whole video.
 */
@Composable
private fun CueList(
    cues: List<dev.videosub.vi.ui.model.CueRow>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalAppColors.current
    AppCard(modifier = modifier.fillMaxWidth(), padding = 0.dp) {
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(cues) { index, cue ->
                val active = index == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (active) colors.accent.copy(alpha = 0.09f) else Color.Transparent,
                        )
                        .clickable { onSelect(index) }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = cue.time,
                        style = VType.caption,
                        color = if (active) colors.accentInk else colors.textMuted,
                        modifier = Modifier.width(42.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = cue.text,
                        style = VType.body.copy(fontSize = 14.sp, lineHeight = 20.sp),
                        color = if (active) colors.textPrimary else colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (index != cues.lastIndex) {
                    Hairline(modifier = Modifier.padding(start = 14.dp))
                }
            }
        }
    }
}

@Composable
private fun StillImage(bitmap: androidx.compose.ui.graphics.ImageBitmap?) {
    val colors = LocalAppColors.current
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Box(
            Modifier
                .fillMaxSize()
                .background(colors.surfaceRaised),
        )
    }
}

@Composable
private fun ResultHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
) {
    val colors = LocalAppColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(VShape.chip)
                .background(tint.copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(21.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = VType.title,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = VType.caption,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FailurePanel(
    data: ResultData,
    onOpenLog: () -> Unit,
) {
    val colors = LocalAppColors.current
    val failure = data.failure ?: return
    AppCard(modifier = Modifier.fillMaxWidth(), padding = 16.dp) {
        Text(
            text = failure.message,
            style = VType.label.copy(fontSize = 13.sp, lineHeight = 19.sp),
            color = colors.textSecondary,
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 5.dp)
                    .size(5.dp)
                    .clip(VShape.chip)
                    .background(colors.success),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = stringResource(R.string.result_error_safe),
                style = VType.caption,
                color = colors.textMuted,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        QuietButton(
            text = stringResource(R.string.view_log),
            onClick = onOpenLog,
            tint = colors.accentInk,
            horizontalPadding = 0.dp,
        )
    }
    Spacer(Modifier.height(14.dp))
    Text(
        text = stringResource(R.string.result_error_hint),
        style = VType.caption,
        color = colors.textMuted,
        modifier = Modifier.fillMaxWidth(),
    )
}
