package dev.videosub.detect

/** Synthetic ARGB frames with glyph-like shapes, for tests and smoke checks. */
object Synth {

    const val WHITE = -0x1
    const val BLACK = -0x1000000

    fun frame(w: Int, h: Int, bg: Int = BLACK): IntArray = IntArray(w * h) { bg }

    /** Fill a rectangle, right/bottom exclusive, clipped. */
    fun rect(f: IntArray, w: Int, h: Int, left: Int, top: Int, right: Int, bottom: Int, color: Int) {
        val l = left.coerceAtLeast(0)
        val t = top.coerceAtLeast(0)
        val r = right.coerceAtMost(w)
        val b = bottom.coerceAtMost(h)
        for (y in t until b) {
            val base = y * w
            for (x in l until r) f[base + x] = color
        }
    }

    /**
     * Draw [chars] glyph-like cells of [cellW]x[cellH] starting at (x, y).
     * The same [seed] always draws the same pixels; different seeds draw different ink.
     */
    fun text(
        f: IntArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        chars: Int,
        seed: Int,
        cellW: Int = 18,
        cellH: Int = 24,
        color: Int = WHITE,
    ) {
        for (c in 0 until chars) {
            val cx = x + c * cellW
            val pattern = (seed * 7 + c * 5) % 3
            when (pattern) {
                0 -> {
                    hbar(f, w, h, cx + 2, y + 4, cx + cellW - 3, color)
                    hbar(f, w, h, cx + 2, y + cellH / 2 - 1, cx + cellW - 3, color)
                    hbar(f, w, h, cx + 2, y + cellH - 7, cx + cellW - 3, color)
                    vbar(f, w, h, cx + cellW / 2 - 1, y + 3, y + cellH - 4, color)
                }
                1 -> {
                    vbar(f, w, h, cx + 3, y + 3, y + cellH - 4, color)
                    vbar(f, w, h, cx + cellW - 6, y + 3, y + cellH - 4, color)
                    hbar(f, w, h, cx + 2, y + cellH / 2 - 1, cx + cellW - 3, color)
                    hbar(f, w, h, cx + 2, y + cellH - 6, cx + cellW - 3, color)
                }
                else -> {
                    hbar(f, w, h, cx + 2, y + 3, cx + cellW - 3, color)
                    for (k in 0 until 6) {
                        val sx = cx + 3 + k
                        val sy = y + 6 + k * 2
                        rect(f, w, h, sx, sy, sx + 3, sy + 3, color)
                    }
                    hbar(f, w, h, cx + 2, y + cellH - 6, cx + cellW - 3, color)
                }
            }
        }
    }

    /**
     * A thin, sparse caption line: a few small marks spread over a wide, tall box, like dim or
     * anti-aliased text whose only surviving mask pixels are stroke edges.
     */
    fun sparseText(f: IntArray, w: Int, h: Int, x: Int, y: Int, chars: Int, seed: Int) {
        for (c in 0 until chars) {
            val jitter = (seed * 7 + c * 5) % 9
            val cx = x + c * 22 + jitter
            val mh = if ((c + seed) % 3 == 0) 8 else 12
            rect(f, w, h, cx, y, cx + 2, y + mh, WHITE)
        }
    }

    fun hbar(f: IntArray, w: Int, h: Int, x0: Int, y: Int, x1: Int, color: Int) {
        rect(f, w, h, x0, y, x1, y + 3, color)
    }

    fun vbar(f: IntArray, w: Int, h: Int, x: Int, y0: Int, y1: Int, color: Int) {
        rect(f, w, h, x, y0, x + 3, y1, color)
    }
}
