package dev.videosub.vi.ocr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.ui.components.BottomSheet
import dev.videosub.vi.ui.components.PrimaryButton
import dev.videosub.vi.ui.components.QuietButton
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * The accurate-model prompt: one sheet, one decision at a time.
 *
 * It exists so the download is never a job the person discovers later. The size is on screen before
 * anything is fetched, the transfer can be stopped while it runs, a failure says what happened and
 * that the bundled tier still reads, and the offer can be deferred to the next launch. It is drawn in
 * the app's own layer rather than as a platform dialog, so it keeps the app's corners, scrim and
 * type, and it renders in a screenshot test. The words live in `res/values*`, the flow lives here.
 */
@Composable
fun OcrModelPromptHost(manager: OcrModelManager, modifier: Modifier = Modifier) {
    val state by manager.state.collectAsState()
    val deferred by manager.deferred.collectAsState()
    var asked by rememberSaveable { mutableStateOf(false) }

    val visible = !deferred && when (state) {
        OcrModelState.Unsupported -> false
        is OcrModelState.Available, is OcrModelState.Interrupted -> true
        is OcrModelState.Downloading, OcrModelState.Verifying -> true
        OcrModelState.Cancelled, is OcrModelState.Failed, OcrModelState.Installed -> asked
    }
    if (!visible) return

    // Read once: the delegated `state` cannot be smart-cast inside the lambdas below.
    val current = state
    val dismiss = {
        asked = false
        manager.defer()
    }
    // A running transfer is stopped with its own button, never by tapping the scrim or pressing back:
    // a sheet that vanishes while bytes keep flowing is exactly the silent job this prompt avoids.
    val dismissable = current !is OcrModelState.Downloading && current != OcrModelState.Verifying

    BottomSheet(
        visible = true,
        onDismiss = { if (dismissable) dismiss() },
        title = stringResource(R.string.ocr_model_title),
        subtitle = stringResource(R.string.ocr_model_subtitle),
        showClose = dismissable,
        modifier = modifier,
    ) {
        PromptBody(state = current, remainingBytes = manager.remainingBytes)
        Spacer(Modifier.height(20.dp))
        PromptActions(
            state = current,
            remainingBytes = manager.remainingBytes,
            requiredBytes = manager.requiredBytes,
            onStart = {
                asked = true
                manager.startInstall()
            },
            onCancel = { manager.cancel() },
            onDismiss = dismiss,
        )
    }
}

@Composable
private fun PromptBody(state: OcrModelState, remainingBytes: Long) {
    val colors = LocalAppColors.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            is OcrModelState.Available -> {
                Text(
                    text = stringResource(R.string.ocr_model_offer, formatModelBytes(remainingBytes)),
                    style = VType.body,
                    color = colors.textSecondary,
                )
                Text(
                    text = stringResource(R.string.ocr_model_offline_note),
                    style = VType.caption,
                    color = colors.textMuted,
                )
            }
            is OcrModelState.Interrupted -> {
                Text(
                    text = stringResource(
                        R.string.ocr_model_resume,
                        formatModelBytes(state.kept),
                        formatModelBytes(state.remaining),
                    ),
                    style = VType.body,
                    color = colors.textSecondary,
                )
                Text(
                    text = stringResource(R.string.ocr_model_bundled_fallback),
                    style = VType.caption,
                    color = colors.textMuted,
                )
            }
            is OcrModelState.Downloading -> {
                val fraction = if (state.total > 0) {
                    (state.downloaded.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                DownloadBar(fraction = fraction)
                Text(
                    text = stringResource(
                        R.string.ocr_model_progress,
                        formatModelBytes(state.downloaded),
                        formatModelBytes(state.total),
                        (fraction * 100).toInt(),
                    ),
                    style = VType.caption,
                    color = colors.textMuted,
                )
            }
            OcrModelState.Verifying -> Text(
                text = stringResource(R.string.ocr_model_verifying),
                style = VType.body,
                color = colors.textSecondary,
            )
            OcrModelState.Installed -> Text(
                text = stringResource(R.string.ocr_model_installed),
                style = VType.body,
                color = colors.textSecondary,
            )
            is OcrModelState.Failed -> {
                Text(
                    text = stringResource(R.string.ocr_model_failed, state.message),
                    style = VType.body,
                    color = colors.textSecondary,
                )
                Text(
                    text = stringResource(
                        if (state.retryable) {
                            R.string.ocr_model_bundled_fallback
                        } else {
                            R.string.ocr_model_not_retryable
                        },
                    ),
                    style = VType.caption,
                    color = colors.textMuted,
                )
            }
            OcrModelState.Cancelled -> {
                Text(
                    text = stringResource(R.string.cancel_notice),
                    style = VType.body,
                    color = colors.textSecondary,
                )
                Text(
                    text = stringResource(R.string.ocr_model_bundled_fallback),
                    style = VType.caption,
                    color = colors.textMuted,
                )
            }
            OcrModelState.Unsupported -> Unit
        }
    }
}

/** The actions for the current state: one primary when there is something to do, one quiet way out. */
@Composable
private fun ColumnScope.PromptActions(
    state: OcrModelState,
    remainingBytes: Long,
    requiredBytes: Long,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        is OcrModelState.Available, is OcrModelState.Interrupted, OcrModelState.Cancelled -> {
            DownloadOffer(remainingBytes, requiredBytes, onStart, onDismiss)
        }
        is OcrModelState.Failed -> {
            if (state.retryable) {
                DownloadOffer(remainingBytes, requiredBytes, onStart, onDismiss)
            } else {
                CloseAction(onDismiss)
            }
        }
        OcrModelState.Installed -> CloseAction(onDismiss)
        is OcrModelState.Downloading -> QuietButton(
            text = stringResource(R.string.cancel),
            onClick = onCancel,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        OcrModelState.Verifying, OcrModelState.Unsupported -> Unit
    }
}

@Composable
private fun ColumnScope.DownloadOffer(
    remainingBytes: Long,
    requiredBytes: Long,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    PrimaryButton(
        text = downloadLabel(remainingBytes, requiredBytes),
        onClick = onStart,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(4.dp))
    QuietButton(
        text = stringResource(R.string.ocr_model_later),
        onClick = onDismiss,
        modifier = Modifier.align(Alignment.CenterHorizontally),
    )
}

@Composable
private fun ColumnScope.CloseAction(onDismiss: () -> Unit) {
    QuietButton(
        text = stringResource(R.string.close),
        onClick = onDismiss,
        modifier = Modifier.align(Alignment.CenterHorizontally),
    )
}

/** A thin bar in the app's own layer: the accent gradient on the quiet track. */
@Composable
private fun DownloadBar(fraction: Float) {
    val colors = LocalAppColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(VShape.pill)
            .background(colors.hairlineStrong),
    ) {
        if (fraction > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(VShape.pill)
                    .background(colors.accentBrush),
            )
        }
    }
}

/** "Tải 21,2 MB" the first time, "Tải tiếp 8,4 MB" after a stopped attempt kept bytes. */
@Composable
private fun downloadLabel(remainingBytes: Long, requiredBytes: Long): String {
    val size = formatModelBytes(remainingBytes)
    return if (remainingBytes < requiredBytes) {
        stringResource(R.string.ocr_model_download_resume, size)
    } else {
        stringResource(R.string.ocr_model_download, size)
    }
}

/**
 * Bytes as the person reads them: decimal megabytes with one Vietnamese decimal comma, so the number
 * in the prompt is the number the transfer actually moves.
 */
fun formatModelBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val tenths = (bytes + 50_000L) / 100_000L
    return "${tenths / 10},${tenths % 10} MB"
}
