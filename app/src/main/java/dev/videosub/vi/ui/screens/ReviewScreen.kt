package dev.videosub.vi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.ui.components.AppCard
import dev.videosub.vi.ui.components.AppTopBar
import dev.videosub.vi.ui.components.BandOverlay
import dev.videosub.vi.ui.components.BottomSheet
import dev.videosub.vi.ui.components.ChoiceChip
import dev.videosub.vi.ui.components.Hairline
import dev.videosub.vi.ui.components.LabeledBlock
import dev.videosub.vi.ui.components.NoteText
import dev.videosub.vi.ui.components.OptionRow
import dev.videosub.vi.ui.components.PrimaryButton
import dev.videosub.vi.ui.components.QuietButton
import dev.videosub.vi.ui.components.SelectorChip
import dev.videosub.vi.ui.components.StatCell
import dev.videosub.vi.ui.components.StatDivider
import dev.videosub.vi.ui.components.StatusLine
import dev.videosub.vi.ui.components.StatusTone
import dev.videosub.vi.ui.components.VideoMetaPill
import dev.videosub.vi.ui.components.VideoStage
import dev.videosub.vi.ui.model.BandState
import dev.videosub.vi.ui.model.ReviewData
import dev.videosub.vi.ui.model.ReviewProblemKind
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/** Which sheet the review screen has open, if any. */
enum class ReviewSheet { LANGUAGE, ENGINE }

/**
 * The checkpoint before the work starts: the frame with the detected subtitle region on it, the two
 * choices that change the result, and one button. Everything a person might doubt is visible here
 * rather than discovered after ten minutes of processing.
 */
@Composable
fun ReviewScreen(
    data: ReviewData,
    onBack: () -> Unit,
    onBandChange: (SubtitleBand) -> Unit,
    onLanguageChange: (String) -> Unit,
    onEngineChange: (String) -> Unit,
    onStart: () -> Unit,
    onRetryDetection: () -> Unit,
    modifier: Modifier = Modifier,
    onEngineSettings: () -> Unit = {},
    startSheet: ReviewSheet? = null,
) {
    val colors = LocalAppColors.current
    var sheet by remember(startSheet) { mutableStateOf(startSheet) }

    Box(modifier = modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val ratio = data.aspectRatio.coerceIn(0.42f, 2.2f)
            val availableWidth = maxWidth
            val maxFrameHeight = (maxHeight * 0.42f).coerceIn(150.dp, 330.dp)
            val frameWidth: androidx.compose.ui.unit.Dp
            val frameHeight: androidx.compose.ui.unit.Dp
            if (availableWidth / ratio <= maxFrameHeight) {
                frameWidth = availableWidth
                frameHeight = availableWidth / ratio
            } else {
                frameHeight = maxFrameHeight
                frameWidth = maxFrameHeight * ratio
            }

            Column(Modifier.fillMaxSize()) {
                AppTopBar(
                    title = stringResource(R.string.review_title),
                    subtitle = data.videoName,
                    onBack = onBack,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(10.dp))
                Box(Modifier.padding(horizontal = 16.dp)) {
                    VideoStage(
                        aspectRatio = ratio,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(frameWidth)
                            .height(frameHeight),
                    ) {
                        if (data.preview != null) {
                            androidx.compose.foundation.Image(
                                bitmap = data.preview,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            FrameStandIn()
                        }
                        BandOverlay(
                            band = SubtitleBand(
                                left = data.bandLeft,
                                top = data.bandTop,
                                right = data.bandRight,
                                bottom = data.bandBottom,
                            ),
                            onBandChange = onBandChange,
                            editable = data.bandState != BandState.DETECTING,
                        )
                        if (data.bandState == BandState.DETECTING) {
                            VideoMetaPill(
                                text = stringResource(R.string.band_detecting),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(10.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(11.dp))
                StatusLine(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    text = bandStatusText(data.bandState),
                    tone = when (data.bandState) {
                        BandState.DETECTED -> StatusTone.GOOD
                        BandState.DETECTING -> StatusTone.NEUTRAL
                        BandState.MISSING -> StatusTone.WARN
                    },
                    trailing = {
                        if (data.bandState == BandState.MISSING) {
                            QuietButton(
                                text = stringResource(R.string.detect_again),
                                onClick = onRetryDetection,
                                icon = Icons.Rounded.Refresh,
                                tint = colors.accentInk,
                                horizontalPadding = 0.dp,
                            )
                        }
                    },
                )

                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.band_hint),
                    style = VType.caption,
                    color = colors.textMuted,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(15.dp))
                LabeledBlock(
                    label = stringResource(R.string.label_language),
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Spacer(Modifier.height(1.dp))
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    data.languages.forEach { language ->
                        ChoiceChip(
                            label = language.label,
                            selected = language.id == data.selectedLanguageId,
                            onClick = { onLanguageChange(language.id) },
                            dense = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(Modifier.height(15.dp))
                LabeledBlock(
                    label = stringResource(R.string.label_engine),
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    SelectorChip(
                        value = data.engine.label,
                        hint = data.engine.badge,
                        onClick = { sheet = ReviewSheet.ENGINE },
                    )
                }

                if (data.problem != null) {
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.padding(horizontal = 16.dp)) {
                    ProblemCard(
                        title = data.problem.title,
                        message = data.problem.message,
                        actionLabel = when (data.problem.kind) {
                            ReviewProblemKind.API_KEY -> stringResource(R.string.problem_api_key_action)
                            else -> stringResource(R.string.detect_again)
                        },
                        onAction = if (data.problem.kind == ReviewProblemKind.API_KEY) {
                            { sheet = ReviewSheet.ENGINE }
                        } else {
                            onRetryDetection
                        },
                    )
                    }
                } else {
                    Spacer(Modifier.height(14.dp))
                    AppCard(padding = 0.dp, modifier = Modifier.padding(horizontal = 16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatCell(
                                label = stringResource(R.string.stat_duration),
                                value = data.duration,
                                modifier = Modifier.weight(1f),
                            )
                            StatDivider()
                            StatCell(
                                label = stringResource(R.string.stat_resolution),
                                value = data.resolution,
                                modifier = Modifier
                                    .weight(1.3f)
                                    .padding(start = 14.dp),
                            )
                            StatDivider()
                            StatCell(
                                label = stringResource(R.string.stat_size),
                                value = data.size,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 14.dp),
                            )
                        }
                    }
                }

                if (data.coverage != null) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            Modifier
                                .padding(top = 6.dp)
                                .size(5.dp)
                                .clip(VShape.chip)
                                .background(colors.success),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = data.coverage,
                            style = VType.caption,
                            color = colors.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(Modifier.weight(0.55f))
                Text(
                    text = data.estimate,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    style = VType.caption,
                    color = colors.textMuted,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.weight(0.2f))
                PrimaryButton(
                    text = stringResource(R.string.start_cta),
                    onClick = onStart,
                    enabled = data.canStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )
                if (data.detectionEstimate != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = data.detectionEstimate,
                        style = VType.caption,
                        color = colors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                }
                Spacer(Modifier.height(9.dp))
                Text(
                    text = stringResource(R.string.review_note),
                    style = VType.caption,
                    color = colors.textMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(14.dp))
            }
        }

        BottomSheet(
            visible = sheet == ReviewSheet.LANGUAGE,
            onDismiss = { sheet = null },
            title = stringResource(R.string.language_sheet_title),
            subtitle = stringResource(R.string.language_sheet_subtitle),
        ) {
            data.languages.forEach { language ->
                OptionRow(
                    title = language.label,
                    subtitle = language.hint,
                    selected = language.id == data.selectedLanguageId,
                    onClick = {
                        onLanguageChange(language.id)
                        sheet = null
                    },
                )
            }
        }

        BottomSheet(
            visible = sheet == ReviewSheet.ENGINE,
            onDismiss = { sheet = null },
            title = stringResource(R.string.engine_sheet_title),
            subtitle = stringResource(R.string.engine_sheet_subtitle),
        ) {
            data.engines.forEach { engine ->
                OptionRow(
                    title = engine.label,
                    subtitle = engine.hint,
                    selected = engine.id == data.engine.id,
                    onClick = {
                        onEngineChange(engine.id)
                        sheet = null
                    },
                )
            }
            if (data.engine.needsSetup) {
                Spacer(Modifier.height(4.dp))
                Hairline(modifier = Modifier.padding(vertical = 4.dp))
                OptionRow(
                    title = stringResource(R.string.engine_settings_title),
                    subtitle = stringResource(R.string.engine_settings_subtitle),
                    onClick = {
                        sheet = null
                        onEngineSettings()
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            NoteText(text = stringResource(R.string.engine_sheet_note))
        }
    }
}

@Composable
private fun bandStatusText(state: BandState): String = when (state) {
    BandState.DETECTED -> stringResource(R.string.band_detected)
    BandState.DETECTING -> stringResource(R.string.band_detecting)
    BandState.MISSING -> stringResource(R.string.band_missing)
}

/** An explanation with a way out, not a red banner. */
@Composable
private fun ProblemCard(
    title: String,
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val colors = LocalAppColors.current
    AppCard(padding = 14.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .padding(top = 3.dp)
                    .size(width = 3.dp, height = 30.dp)
                    .clip(VShape.pill)
                    .background(colors.warning),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = VType.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(3.dp))
                Text(text = message, style = VType.caption, color = colors.textSecondary)
                Spacer(Modifier.height(4.dp))
                QuietButton(
                    text = actionLabel,
                    onClick = onAction,
                    tint = colors.accentInk,
                    horizontalPadding = 0.dp,
                )
            }
        }
    }
}

/** Shown when the video has no preview frame yet: the app's own idea of a frame. */
@Composable
private fun FrameStandIn() {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(
                        androidx.compose.ui.graphics.Color(0xFF1C1B22),
                        androidx.compose.ui.graphics.Color(0xFF0F0F14),
                    ),
                ),
            ),
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.16f),
            modifier = Modifier
                .align(Alignment.Center)
                .size(36.dp),
        )
    }
}
