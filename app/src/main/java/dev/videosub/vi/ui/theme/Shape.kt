package dev.videosub.vi.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object VShape {
    /** Cards and video frames. */
    val card = RoundedCornerShape(24.dp)

    /** Bottom sheets: rounds the top only, because the bottom edge is off screen. */
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    /** Anything nested inside a card: thumbnails, chips' containers, list rows. */
    val inner = RoundedCornerShape(12.dp)
    val innerBig = RoundedCornerShape(16.dp)

    /** Buttons are pills; so are chips, which keeps one silhouette for "you can press this". */
    val pill = CircleShape
    val chip = CircleShape
}

internal val MaterialShapes = Shapes(
    extraSmall = VShape.inner,
    small = VShape.inner,
    medium = VShape.innerBig,
    large = VShape.card,
    extraLarge = VShape.card,
)
