package dev.videosub.vi.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * The cloud engine's two pieces of configuration. It is a sheet, not a settings screen: the only
 * reason to open it is that the engine you picked needs a key, and it closes when the key is saved.
 */
@Composable
fun CloudSettingsSheet(
    visible: Boolean,
    settings: AppSettings,
    onSave: (baseUrl: String, model: String, apiKey: String?) -> Unit,
    onClearKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalAppColors.current
    var baseUrl by remember(settings.baseUrl, visible) { mutableStateOf(settings.baseUrl) }
    var model by remember(settings.model, visible) { mutableStateOf(settings.model) }
    var apiKey by remember(visible) { mutableStateOf("") }

    BottomSheet(
        visible = visible,
        onDismiss = onDismiss,
        title = stringResource(R.string.engine_settings_title),
        subtitle = stringResource(R.string.engine_settings_subtitle),
    ) {
        AppTextField(
            label = stringResource(R.string.engine_base_url),
            value = baseUrl,
            onValueChange = { baseUrl = it },
            keyboardType = KeyboardType.Uri,
        )
        Spacer(Modifier.height(12.dp))
        AppTextField(
            label = stringResource(R.string.engine_model),
            value = model,
            onValueChange = { model = it },
        )
        Spacer(Modifier.height(12.dp))
        AppTextField(
            label = stringResource(R.string.engine_api_key),
            value = apiKey,
            onValueChange = { apiKey = it },
            secret = true,
            placeholder = stringResource(
                if (settings.hasApiKey) R.string.engine_api_key_saved else R.string.engine_api_key_empty,
            ),
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (settings.hasApiKey) {
                QuietButton(
                    text = stringResource(R.string.engine_clear_key),
                    onClick = onClearKey,
                    tint = colors.danger,
                )
            }
            Spacer(Modifier.weight(1f))
            PrimaryButton(
                text = stringResource(R.string.engine_save),
                onClick = { onSave(baseUrl, model, apiKey.ifBlank { null }) },
                modifier = Modifier.fillMaxWidth(0.42f),
            )
        }
        Spacer(Modifier.height(6.dp))
    }
}

/** A text field with the app's shape and hairlines; Material's boxed field is too loud for this. */
@Composable
fun AppTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val colors = LocalAppColors.current
    Column(modifier.fillMaxWidth()) {
        Text(text = label, style = VType.caption, color = colors.textMuted)
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VShape.inner)
                .background(colors.background)
                .border(1.dp, colors.hairline, VShape.inner)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = VType.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                visualTransformation = if (secret) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (value.isEmpty() && placeholder != null) {
                        Text(
                            text = placeholder,
                            style = VType.body,
                            color = colors.textMuted,
                            maxLines = 1,
                        )
                    }
                    inner()
                },
            )
        }
    }
}
