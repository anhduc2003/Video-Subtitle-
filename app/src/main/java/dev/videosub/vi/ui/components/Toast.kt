package dev.videosub.vi.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VMotion
import dev.videosub.vi.ui.theme.VShape
import dev.videosub.vi.ui.theme.VType

/**
 * The one-line confirmation the app shows after a save or a share. A floating pill on the dark glass
 * rather than a Material snackbar, because a snackbar with a leading bar looks like an error even
 * when it is not.
 */
@Composable
fun Toast(text: String?, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    AnimatedVisibility(
        visible = text != null,
        modifier = modifier,
        enter = slideInVertically(VMotion.settle()) { it / 2 } + fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .clip(VShape.pill)
                .background(colors.surfaceRaised)
                .border(1.dp, colors.hairline, VShape.pill)
                .padding(horizontal = 18.dp, vertical = 11.dp),
        ) {
            Text(
                text = text.orEmpty(),
                style = VType.label,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
        }
    }
}
