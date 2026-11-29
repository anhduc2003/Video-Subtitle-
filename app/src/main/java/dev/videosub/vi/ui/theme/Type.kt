package dev.videosub.vi.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.videosub.vi.R

/**
 * Be Vietnam Pro ships in `res/font` (SIL OFL 1.1): it was drawn for Vietnamese diacritics, so the
 * stacked marks on ế ộ ữ keep their height at every size instead of colliding with the line above.
 * Four static weights cover the scale; nothing is downloaded at runtime.
 */
val BeVietnamPro = FontFamily(
    Font(R.font.be_vietnam_pro_regular, FontWeight.Normal),
    Font(R.font.be_vietnam_pro_medium, FontWeight.Medium),
    Font(R.font.be_vietnam_pro_semibold, FontWeight.SemiBold),
    Font(R.font.be_vietnam_pro_bold, FontWeight.Bold),
)

/** The five steps of the scale, plus the two display sizes the flow needs. */
object VType {
    val display = TextStyle(
        fontFamily = BeVietnamPro,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.3).sp,
    )
    val title = TextStyle(
        fontFamily = BeVietnamPro,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.1).sp,
    )
    val body = TextStyle(
        fontFamily = BeVietnamPro,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    )
    val label = TextStyle(
        fontFamily = BeVietnamPro,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )
    val caption = TextStyle(
        fontFamily = BeVietnamPro,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )

    /** Buttons and chips: body size, but they carry weight so they read as controls. */
    val button = body.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    val buttonSmall = label.copy(fontWeight = FontWeight.SemiBold)

    /** The one big number on the processing screen. Tabular so the percent does not jitter. */
    val numeral = TextStyle(
        fontFamily = BeVietnamPro,
        fontWeight = FontWeight.SemiBold,
        fontSize = 46.sp,
        lineHeight = 50.sp,
        letterSpacing = (-1.2).sp,
        fontFeatureSettings = "tnum",
    )

    /** Section eyebrows: small, tracked out, secondary. */
    val eyebrow = caption.copy(
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.8.sp,
    )

    val titleSmall = title.copy(fontSize = 17.sp, lineHeight = 22.sp)
}

internal val MaterialTypography = Typography(
    displaySmall = VType.display,
    headlineLarge = VType.display,
    headlineSmall = VType.title,
    titleLarge = VType.title,
    titleMedium = VType.titleSmall,
    titleSmall = VType.buttonSmall,
    bodyLarge = VType.body,
    bodyMedium = VType.body.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = VType.caption,
    labelLarge = VType.button,
    labelMedium = VType.label,
    labelSmall = VType.caption.copy(fontWeight = FontWeight.Medium),
)
