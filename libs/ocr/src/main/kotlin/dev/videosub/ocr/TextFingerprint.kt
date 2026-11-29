package dev.videosub.ocr

/*
 * Ported from CapCap — https://github.com/notepower2k1/CapCap (Apache-2.0),
 * `app/ocr_processor.py`: `_crop_hash` and `_hamming_distance`.
 *
 * Re-expressed in Kotlin: the technique, not the code. Attribution and the full licence notice
 * are in libs/ocr/THIRD-PARTY.md.
 */

/**
 * The binary "text mask" of one crop: which pixels are bright enough, and saturated enough, to be a
 * subtitle glyph rather than scenery.
 *
 * Subtitles are almost universally white or amber-yellow text with a dark outline. Anything else in
 * the crop — a face, a wall, a moving background — is scenery, and scenery moves. A fingerprint over
 * the raw pixels therefore reports "changed" on every frame of a panning shot; a fingerprint over
 * this mask reports "changed" only when the glyphs themselves appear, disappear, or change.
 *
 * @property bits row-major, one entry per pixel, true when that pixel is caption-like.
 */
class TextMask(val width: Int, val height: Int, val bits: BooleanArray) {

    init {
        require(width > 0 && height > 0) { "empty mask" }
        require(bits.size == width * height) { "mask holds ${bits.size} bits, needs ${width * height}" }
    }

    /** Pixels the mask considers text. Zero means the crop is blank: no glyph at all. */
    val activePixels: Int = bits.count { it }

    /** Fraction of the crop the mask covers. A crop that is mostly text is not a subtitle crop. */
    val activeRatio: Float get() = activePixels.toFloat() / bits.size

    fun sameShapeAs(other: TextMask): Boolean = width == other.width && height == other.height

    override fun equals(other: Any?): Boolean =
        other is TextMask && width == other.width && height == other.height && bits.contentEquals(other.bits)

    override fun hashCode(): Int = (width * 31 + height) * 31 + bits.contentHashCode()

    override fun toString(): String = "TextMask(${width}x$height, $activePixels active)"
}

/**
 * Change detection for subtitle crops, by shape of the text rather than by pixels.
 *
 * Two frames of the same caption over a different background have the same mask and a distance of
 * 0, so the second frame needs no recognition. Two different captions differ in glyph shape and land
 * far above the threshold — the source project measured 20-70 % difference on a real line change,
 * against 0.10 for "same caption".
 *
 * The three edge cases are the ones that decide whether a gate is safe:
 * - both blank: 0.0, they are equally empty and nothing was lost by skipping;
 * - one blank, one not: 1.0, never treat "text appeared" as "nothing changed";
 * - different crop sizes: 1.0, the masks are not comparable and guessing invites a wrong skip.
 *
 * The normalisation is the union of the two masks, not the crop area. A short caption on a wide crop
 * is a few hundred active pixels out of a hundred thousand; dividing by the area would call any two
 * captions identical. Dividing by the union measures how much of the *ink* moved.
 */
object TextFingerprint {

    /** Distance under which two masks are the same caption. CapCap's `OCR_HASH_THRESHOLD`. */
    const val DEFAULT_THRESHOLD = 0.10f

    private const val WHITE_VALUE = 160
    private const val WHITE_MAX_SATURATION = 60
    private const val YELLOW_HUE_MIN = 15
    private const val YELLOW_HUE_MAX = 40
    private const val YELLOW_MIN_SATURATION = 40
    private const val YELLOW_VALUE = 130

    /** The text mask of [img]: white pixels and amber-yellow pixels, nothing else. */
    fun maskOf(img: RgbImage): TextMask {
        val bits = BooleanArray(img.width * img.height)
        for (i in bits.indices) bits[i] = isCaptionPixel(img.pixels[i])
        return TextMask(img.width, img.height, bits)
    }

    /**
     * Normalised difference between two masks: differing active pixels over the union of active
     * pixels, in `[0, 1]`.
     */
    fun distance(a: TextMask, b: TextMask): Float {
        if (!a.sameShapeAs(b)) return 1f
        var union = 0
        var differ = 0
        for (i in a.bits.indices) {
            val left = a.bits[i]
            val right = b.bits[i]
            if (left || right) union++
            if (left != right) differ++
        }
        if (union == 0) return 0f
        return differ.toFloat() / union
    }

    /** True when [current] carries the same caption as [previous] and does not need recognition. */
    fun unchanged(current: TextMask, previous: TextMask, threshold: Float = DEFAULT_THRESHOLD): Boolean =
        distance(current, previous) < threshold

    private fun isCaptionPixel(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val value = maxOf(r, g, b)
        val diff = value - minOf(r, g, b)
        if (value > WHITE_VALUE && saturation(diff, value) < WHITE_MAX_SATURATION) return true
        if (value <= YELLOW_VALUE || diff == 0) return false
        val saturation = saturation(diff, value)
        if (saturation <= YELLOW_MIN_SATURATION) return false
        val hue = hue(r, g, b, value, diff)
        return hue in YELLOW_HUE_MIN..YELLOW_HUE_MAX
    }

    /** OpenCV reports saturation on 0..255 for 8-bit images: `round(diff * 255 / value)`. */
    private fun saturation(diff: Int, value: Int): Int =
        if (value == 0) 0 else Math.round(diff * 255f / value)

    /**
     * Hue on OpenCV's 0..179 scale, i.e. degrees divided by two, rounded. Ties for the maximum
     * channel resolve to red first, which is what OpenCV's `if (v == r)` chain does.
     */
    private fun hue(r: Int, g: Int, b: Int, value: Int, diff: Int): Int {
        var degrees = when (value) {
            r -> (g - b) * 60f / diff
            g -> 120f + (b - r) * 60f / diff
            else -> 240f + (r - g) * 60f / diff
        }
        if (degrees < 0f) degrees += 360f
        return Math.round(degrees / 2f).coerceIn(0, 179)
    }
}

/**
 * Holds the previous crop's mask so a frame loop can ask one question per sampled frame: does this
 * frame need recognition, or does it carry the caption already read?
 *
 * ```kotlin
 * val gate = FrameGate()
 * for (frame in frames) {
 *     val crop = CropPrep.prepareForOcr(frame)
 *     when (gate.classify(crop)) {
 *         Decision.SameAsPrevious -> emit(previousText) // no recognition
 *         Decision.Blank -> emitNothing()
 *         Decision.Changed -> emit(engine.recognize(crop))
 *     }
 * }
 * ```
 *
 * [classify] never forgets a frame it skipped as blank: a blank crop that follows a blank crop is
 * [Decision.Blank] again, while a blank crop that follows text is [Decision.ChangedWithNoText],
 * because the caption left the screen and a cue has to close.
 */
class FrameGate(private val threshold: Float = TextFingerprint.DEFAULT_THRESHOLD) {

    enum class Decision {
        /** Same caption as the last recognised frame: reuse that text, spend no recognition. */
        SameAsPrevious,

        /** No glyphs and no glyphs before: nothing on screen, nothing to do. */
        Blank,

        /** Glyphs disappeared: the previous caption ended here. */
        ChangedWithNoText,

        /** A different caption: recognise this crop. */
        Changed,
    }

    private var previous: TextMask? = null

    /** The last mask this gate saw. Null before the first [classify]. */
    val previousMask: TextMask? get() = previous

    /** Classifies [crop] against the previous one and remembers it. */
    fun classify(crop: RgbImage): Decision = classifyMask(TextFingerprint.maskOf(crop))

    /** Classifies an already-computed [mask] against the previous one and remembers it. */
    fun classifyMask(mask: TextMask): Decision {
        val last = previous
        previous = mask
        if (mask.activePixels == 0) return if (last == null || last.activePixels == 0) Decision.Blank else Decision.ChangedWithNoText
        if (last != null && last.activePixels > 0 && TextFingerprint.unchanged(mask, last, threshold)) {
            return Decision.SameAsPrevious
        }
        return Decision.Changed
    }

    fun reset() {
        previous = null
    }
}
