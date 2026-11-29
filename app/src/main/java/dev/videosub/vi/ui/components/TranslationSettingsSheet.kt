package dev.videosub.vi.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.pipeline.MaskStyle
import dev.videosub.vi.pipeline.ProviderOption

@Composable
fun providerLabel(labelKey: String): String {
    val context = LocalContext.current
    val resId = remember(labelKey) {
        context.resources.getIdentifier("provider_$labelKey", "string", context.packageName)
    }
    return if (resId != 0) context.getString(resId) else labelKey
}

/**
 * Where the person chooses the backend and types a key. The key field never shows a stored value:
 * the placeholder only says one exists, and an untouched field never overwrites it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslationSettingsSheet(
    settings: AppSettings,
    providers: List<ProviderOption>,
    onSelectProvider: (String) -> Unit,
    onSelectMaskStyle: (MaskStyle) -> Unit,
    onSaveCloud: (baseUrl: String, model: String, apiKey: String?) -> Unit,
    onClearKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val selected = providers.firstOrNull { it.id == settings.providerId } ?: providers.firstOrNull()
    var apiKey by remember { mutableStateOf("") }
    var baseUrl by remember(settings.baseUrl) { mutableStateOf(settings.baseUrl) }
    var model by remember(settings.model) { mutableStateOf(settings.model) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.settings_provider_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            providers.forEach { provider ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = provider.id == settings.providerId,
                            onClick = { onSelectProvider(provider.id) },
                        )
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = provider.id == settings.providerId,
                        onClick = { onSelectProvider(provider.id) },
                    )
                    Column(modifier = Modifier.padding(start = 8.dp)) {
                        Text(providerLabel(provider.labelKey), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = stringResource(
                                if (provider.isOffline) R.string.provider_offline_hint
                                else R.string.provider_cloud_hint,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (selected != null && selected.hintKey.isNotEmpty()) {
                val context = LocalContext.current
                val hintRes = remember(selected.hintKey) {
                    context.resources.getIdentifier(
                        "provider_hint_${selected.hintKey}",
                        "string",
                        context.packageName,
                    )
                }
                if (hintRes != 0) {
                    Text(
                        text = context.getString(hintRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            if (selected != null && (selected.requiresBaseUrl || selected.requiresApiKey)) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(stringResource(R.string.settings_base_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (selected.supportsModel) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text(stringResource(R.string.settings_model)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (selected.requiresApiKey) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(stringResource(R.string.settings_api_key)) },
                        placeholder = {
                            Text(
                                stringResource(
                                    if (settings.hasApiKey) R.string.settings_api_key_saved
                                    else R.string.settings_api_key_empty,
                                ),
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.settings_security_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (settings.hasApiKey) {
                        OutlinedButton(onClick = onClearKey) { Text(stringResource(R.string.clear_key)) }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.label_mask),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                FilterChip(
                    selected = settings.maskStyle == MaskStyle.SOLID,
                    onClick = { onSelectMaskStyle(MaskStyle.SOLID) },
                    label = { Text(stringResource(R.string.mask_solid)) },
                )
                FilterChip(
                    selected = settings.maskStyle == MaskStyle.BLUR,
                    onClick = { onSelectMaskStyle(MaskStyle.BLUR) },
                    label = { Text(stringResource(R.string.mask_blur)) },
                )
            }

            Spacer(Modifier.height(20.dp))
            Button(
                onClick = {
                    onSaveCloud(baseUrl, model, apiKey.ifBlank { null })
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) { Text(stringResource(R.string.save)) }
        }
    }
}
