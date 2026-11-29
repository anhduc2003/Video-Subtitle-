package dev.videosub.ocr

import kotlin.math.roundToInt

/*
 * Ported from CapCap — https://github.com/notepower2k1/CapCap (Apache-2.0),
 * `app/ocr_processor.py`: `_dim_background_for_ocr` and the width cap inside `ocr_frame`.
 *
 * Re-expressed in Kotlin: the technique, not the code. Attribution and the full licence notice
 * are in libs/ocr/THIRD-PARTY.md.
 */

/**
 * What a crop goes through before the recogniser sees it: one downscale, then the background is
 * pushed down to a fifth of its brightness so only the glyphs are left bright.
 *
 * The dimming is the part that earns its cost. A recogniser asked to read white text on a busy
 * background splits glyphs at the seams the background cuts through them — 你 read as 亻尔, an
 * outline read as a second character, noise read as a character that was never there. Multiplying
 * every non-caption pixel by 0.2 leaves the caption's own contrast intact and removes the rest of
 * the picture from the recogniser's decision.
 *
 * Two guards keep the dimming from destroying a crop it cannot help:
 * - almost no text pixels: the mask found nothing, so dimming would black out the whole crop;
 * - more than half the crop is "text": the mask has swallowed the picture (a bright wall, a white
 *   sky), and dimming it is the same mistake with extra steps.
 *
 * The width cap is not cosmetic. Recognition resamples a line to a fixed height, so a crop wider
 * than [MAX_CROP_WIDTH] buys no accuracy and costs detector time proportional to its pixels.
 */
object CropPrep {

    /** Widest crop handed to the detector; wider ones are scaled down first, keeping the aspect. */
    const val MAX_CROP_WIDTH = 960

    /** Multiplier applied to every non-caption pixel. */
    const val BACKGROUND_DIM_FACTOR = 0.20f

    /** Below this fraction, with fewer than [MIN_TEXT_PIXELS], a mask is noise and dimming is skipped. */
    const val MIN_TEXT_RATIO = 0.00005

    /** Below this many active pixels, the same. */
    const val MIN_TEXT_PIXELS = 20

    /** Above this fraction the mask is the picture, not the caption, and dimming is skipped. */
    const val MAX_TEXT_RATIO = 0.50f

    /** Scales [crop] down to [maxWidth] wide. A crop already narrow enough is returned as it is. */
    fun capWidth(crop: RgbImage, maxWidth: Int = MAX_CROP_WIDTH): RgbImage {
        if (crop.width <= maxWidth) return crop
        val scale = maxWidth.toFloat() / crop.width
        val height = (crop.height * scale).toInt().coerceAtLeast(1)
        return ImageOps.resizeBilinear(crop, maxWidth, height)
    }

    /**
     * Multiplies every pixel outside the text mask by [factor]. Returns [crop] untouched when the
     * mask is too sparse or too dense to be a caption.
     */
    fun dimBackground(crop: RgbImage, factor: Float = BACKGROUND_DIM_FACTOR): RgbImage {
        require(factor > 0f && factor <= 1f) { "dim factor must be in (0, 1], was $factor" }
        val mask = TextFingerprint.maskOf(crop)
        val active = mask.activePixels
        val ratio = active.toFloat() / mask.bits.size
        if ((ratio < MIN_TEXT_RATIO && active < MIN_TEXT_PIXELS) || ratio > MAX_TEXT_RATIO) return crop
        val out = IntArray(crop.pixels.size)
        for (i in out.indices) {
            val p = crop.pixels[i]
            out[i] = if (mask.bits[i]) p else scale(p, factor)
        }
        return RgbImage(crop.width, crop.height, out)
    }

    /** The full crop pipeline: cap the width, then dim the background. */
    fun prepareForOcr(
        crop: RgbImage,
        maxWidth: Int = MAX_CROP_WIDTH,
        dimFactor: Float = BACKGROUND_DIM_FACTOR,
    ): RgbImage = dimBackground(capWidth(crop, maxWidth), dimFactor)

    private fun scale(argb: Int, factor: Float): Int {
        val r = (((argb shr 16) and 0xFF) * factor).roundToInt()
        val g = (((argb shr 8) and 0xFF) * factor).roundToInt()
        val b = ((argb and 0xFF) * factor).roundToInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
