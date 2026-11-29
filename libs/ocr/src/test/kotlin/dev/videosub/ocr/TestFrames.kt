package dev.videosub.ocr

/**
 * Synthetic frames for the change-detection and blank-region tests.
 *
 * Two kinds of scenery, because the two questions they answer are different:
 * - [calm] paints only colours that cannot pass the caption test, so any mask difference after a
 *   repaint is a real bug in the comparison rather than a property of the picture.
 * - [bright] paints a bright, low-saturation background with a little motion — the overhead light,
 *   the sky, the white wall behind a talking head. Those pixels do land in the mask, which is why
 *   the test asserts "small", not "zero".
 */
object TestFrames {

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val YELLOW = 0xFFFFDC00.toInt()

    fun image(width: Int, height: Int, fill: Int): RgbImage = RgbImage(width, height, IntArray(width * height) { fill })

    /** Dark scenery, redrawn differently for each [seed], containing no caption-coloured pixel. */
    fun calm(width: Int, height: Int, seed: Int): RgbImage {
        val pixels = IntArray(width * height)
        val random = java.util.Random(seed.toLong())
        val palette = intArrayOf(
            0xFF101820.toInt(), 0xFF1E2A38.toInt(), 0xFF2C1A12.toInt(), 0xFF123018.toInt(),
            0xFF301020.toInt(), 0xFF0A0A0A.toInt(), 0xFF202020.toInt(), 0xFF0060B0.toInt(),
            0xFF208040.toInt(), 0xFF802040.toInt(),
        )
        var block = 0
        var colour = palette[0]
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (block++ % 97 == 0) colour = palette[random.nextInt(palette.size)]
                pixels[y * width + x] = colour
            }
        }
        return RgbImage(width, height, pixels)
    }

    /**
     * A bright, low-saturation background that moves: a horizontal wash from mid-grey to near-white,
     * shifted sideways by [seed]. The mask edge sits where the wash crosses the caption threshold, so
     * motion moves that edge by a couple of pixels and leaves the mask almost entirely unchanged —
     * which is exactly the case a raw-pixel comparison gets wrong and this one must survive.
     */
    fun bright(width: Int, height: Int, seed: Int): RgbImage {
        val pixels = IntArray(width * height)
        val random = java.util.Random(seed.toLong())
        val phase = seed * 2
        for (y in 0 until height) {
            for (x in 0 until width) {
                val ramp = ((x + phase) % width).toFloat() / width
                val base = (120 + 120 * ramp + random.nextInt(5) - 2).toInt().coerceIn(0, 255)
                val g = (base - 4).coerceIn(0, 255)
                val b = (base - 8).coerceIn(0, 255)
                pixels[y * width + x] = (0xFF shl 24) or (base shl 16) or (g shl 8) or b
            }
        }
        return RgbImage(width, height, pixels)
    }

    /**
     * Paints [columns] runs of [glyphWidth]-wide glyphs starting at [row], leaving [gap] between them:
     * a stand-in for a line of Chinese characters, whose exact shape does not matter for a test about
     * whether the shape changed.
     */
    fun caption(
        base: RgbImage,
        columns: List<Int>,
        row: Int = base.height / 3,
        glyphWidth: Int = 8,
        glyphHeight: Int = 20,
        colour: Int = YELLOW,
    ): RgbImage {
        val pixels = base.pixels.copyOf()
        for (x0 in columns) {
            for (y in row until minOf(row + glyphHeight, base.height)) {
                for (x in x0 until minOf(x0 + glyphWidth, base.width)) {
                    pixels[y * base.width + x] = colour
                }
            }
        }
        return RgbImage(base.width, base.height, pixels)
    }

    /** [source] moved by ([dx], [dy]), what happens when a caption box is re-measured on the next frame. */
    fun shift(source: RgbImage, dx: Int, dy: Int): RgbImage {
        val pixels = IntArray(source.pixels.size) { index ->
            val x = index % source.width + dx
            val y = index / source.width + dy
            if (x in 0 until source.width && y in 0 until source.height) {
                source.pixels[y * source.width + x]
            } else {
                0xFF000000.toInt()
            }
        }
        return RgbImage(source.width, source.height, pixels)
    }

    /** One white glyph, the smallest caption that must survive the blank test. */
    fun singleGlyph(width: Int, height: Int, glyphPixels: Int): RgbImage {
        val img = image(width, height, 0xFF050505.toInt())
        val pixels = img.pixels.copyOf()
        var drawn = 0
        var y = height / 3
        var x = width / 3
        while (drawn < glyphPixels) {
            pixels[y * width + x] = WHITE
            drawn++
            x++
            if (x >= width / 3 + 12) {
                x = width / 3
                y++
            }
        }
        return RgbImage(width, height, pixels)
    }
}
