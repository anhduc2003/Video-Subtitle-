package dev.videosub.vi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.videosub.vi.R
import dev.videosub.vi.ui.components.PrimaryButton
import dev.videosub.vi.ui.components.QuietButton
import dev.videosub.vi.ui.model.FailureData
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * A file the app cannot use: unreadable, empty, a codec the phone cannot decode, or a pick the system
 * refused. It says which of those it is and offers the one useful next step — choosing again — rather
 * than a generic error and a dead end.
 */
@Composable
fun FailureScreen(
    data: FailureData,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    onSecondary: (() -> Unit)? = null,
) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(VShape.chip)
                .background(colors.surface)
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(VShape.chip)
                    .background(colors.warning.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOff,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = data.title,
            style = VType.title,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = data.message,
            style = VType.body,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.94f),
        )
        Spacer(Modifier.height(26.dp))
        PrimaryButton(
            text = data.primaryLabel,
            onClick = onPrimary,
            modifier = Modifier.fillMaxWidth(),
        )
        if (data.secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(6.dp))
            QuietButton(text = data.secondaryLabel, onClick = onSecondary)
        }
        Spacer(Modifier.height(6.dp))
        QuietButton(text = stringResource(R.string.back_home), onClick = onSecondary ?: onPrimary)
    }
}
