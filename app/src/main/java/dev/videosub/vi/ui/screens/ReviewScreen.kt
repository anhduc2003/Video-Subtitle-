package dev.videosub.vi.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.pipeline.MaskStyle
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.ProviderOption
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.ui.ReviewProblem
import dev.videosub.vi.ui.ScreenState
import dev.videosub.vi.ui.components.BandEditor
import dev.videosub.vi.ui.components.formatBytes
import dev.videosub.vi.ui.components.formatFrameRate
import dev.videosub.vi.ui.components.providerLabel

@Composable
fun ReviewScreen(
    state: ScreenState.Review,
    settings: AppSettings,
    providers: List<ProviderOption>,
    onBandChange: (SubtitleBand) -> Unit,
    onRetryDetection: () -> Unit,
    onMaskStyle: (MaskStyle) -> Unit,
    onScriptChange: (OcrScript) -> Unit,
    scripts: List<OcrScript>,
    onStart: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val info = state.info
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = info.displayName ?: stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
        )
        Spacer(Modifier.height(12.dp))
        BandEditor(
            preview = state.preview,
            band = state.band,
            onBandChange = onBandChange,
        )
        Spacer(Modifier.height(10.dp))
        BandStatus(state = state, onRetryDetection = onRetryDetection)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoTile(stringResource(R.string.label_duration), info.readableDuration, Modifier.weight(1f))
            InfoTile(
                stringResource(R.string.label_resolution),
                "${info.width}×${info.height}",
                Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoTile(stringResource(R.string.label_size), formatBytes(info.sizeBytes), Modifier.weight(1f))
            InfoTile (
                stringResource(R.string.label_frame_rate),
                "${formatFrameRate(info.frameRate)} fps",
                Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.label_target), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = stringResource(R.string.target_language_value),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Text(
                text = stringResource(R.string.target_language_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(stringResource(R.string.label_provider), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                val provider = providers.firstOrNull { it.id == settings.providerId }
                Text(
                    text = provider?.let { providerLabel(it.labelKey) } ?: settings.providerId,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.label_mask), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.maskStyle == MaskStyle.SOLID,
                        onClick = { onMaskStyle(MaskStyle.SOLID) },
                        label = { Text(stringResource(R.string.mask_solid)) },
                    )
                    FilterChip(
                        selected = settings.maskStyle == MaskStyle.BLUR,
                        onClick = { onMaskStyle(MaskStyle.BLUR) },
                        label = { Text(stringResource(R.string.mask_blur)) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.label_script), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    scripts.forEach { script ->
                        FilterChip(
                            selected = state.script == script,
                            onClick = { onScriptChange(script) },
                            label = { Text(scriptLabel(script)) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onOpenSettings) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.settings_cta))
                }
            }
        }
        if (state.autoBandFailed) {
            Spacer(Modifier.height(16.dp))
            NoticeBanner(text = stringResource(R.string.band_missing))
        }
        if (state.problem != null) {
            Spacer(Modifier.height(16.dp))
            ProblemBanner(problem = state.problem)
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onStart,
            enabled = state.band != null && !state.detecting,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            Text(stringResource(R.string.start_cta), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(8.dp))
            Icon(Icons.Rounded.ArrowForward, contentDescription = null)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun BandStatus(state: ScreenState.Review, onRetryDetection: () -> Unit) {
    if (state.detecting) {
        Column {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.detecting_band),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if ((state.band?.confidence ?: 0f) > 0.12f) {
                stringResource(R.string.band_detected)
            } else {
                stringResource(R.string.band_manual)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if ((state.band?.confidence ?: 0f) > 0.12f) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetryDetection) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(stringResource(R.string.detecting_band).substringBefore('…'))
        }
    }
    Text(
        stringResource(R.string.band_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun scriptLabel(script: OcrScript): String {
    val context = LocalContext.current
    val resId = remember(script) {
        context.resources.getIdentifier("script_${script.labelKey}", "string", context.packageName)
    }
    return if (resId != 0) context.getString(resId) else script.labelKey
}

@Composable
private fun NoticeBanner(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
fun ProblemBanner(problem: ReviewProblem) {
    val text = when (problem) {
        ReviewProblem.NO_SUBTITLES -> stringResource(R.string.error_no_subtitles)
        ReviewProblem.API_KEY_MISSING -> stringResource(R.string.api_key_required)
        ReviewProblem.TRANSLATION_FAILED -> stringResource(R.string.error_translate)
        ReviewProblem.RENDER_FAILED -> stringResource(R.string.error_render)
        ReviewProblem.GENERIC -> stringResource(R.string.error_generic)
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
private fun InfoTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = value, style = MaterialTheme.typography.titleMedium)
        }
    }
}
