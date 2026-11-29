package dev.videosub.detect

import kotlin.math.abs
import kotlin.math.max

/**
 * Frame-to-frame change map on a coarse cell grid.
 *
 * A cell whose content has not changed for [TrackerConfig.staticSuppressMs], or whose
 * text mask is present in most frames of the stream, is graphic furniture (logo, watermark,
 * channel bug), not a subtitle. Subtitles change text and disappear between lines, so their
 * cells keep resetting.
 */
internal class StaticMap(private val cfg: TrackerConfig) {

    private var cols = 0
    private var rows = 0
    private var cell = 0
    private var width = 0
    private var height = 0

    private var cur = LongArray(0)
    private var prev = LongArray(0)
    private var cellPixels = IntArray(0)
    private var maskCount = IntArray(0)
    private var staticMs = LongArray(0)
    private var maskHits = IntArray(0)
    private var frames = 0

    fun reset() {
        frames = 0
        java.util.Arrays.fill(staticMs, 0L)
        java.util.Arrays.fill(maskHits, 0)
        java.util.Arrays.fill(prev, 0L)
    }

    fun update(luma: IntArray, mask: ByteArray, w: Int, h: Int, dtMs: Long) {
        val c = cfg.staticCellPx.coerceIn(8, 96)
        if (w != width || h != height || c != cell) allocate(w, h, c)
        java.util.Arrays.fill(cur, 0L)
        java.util.Arrays.fill(cellPixels, 0)
        java.util.Arrays.fill(maskCount, 0)
        var cy = 0
        var y = 0
        while (y < h) {
            val yEnd = minOf(y + cell, h)
            var cx = 0
            var x = 0
            while (x < w) {
                val xEnd = minOf(x + cell, w)
                val ci = cy * cols + cx
                var sum = 0L
                var ink = 0
                for (yy in y until yEnd) {
                    val base = yy * w
                    for (xx in x until xEnd) {
                        sum += luma[base + xx]
                        if (mask[base + xx].toInt() != 0) ink++
                    }
                }
                cur[ci] = sum
                cellPixels[ci] = (xEnd - x) * (yEnd - y)
                maskCount[ci] = ink
                cx++
                x = xEnd
            }
            cy++
            y = yEnd
        }
        val cells = cols * rows
        val dt = dtMs.coerceIn(0L, 2000L)
        for (i in 0 until cells) {
            val px = cellPixels[i]
            val changed = px > 0 && abs(cur[i] - prev[i]) > CHANGE_TOL_LUMA * px
            if (changed) {
                staticMs[i] = 0L
            } else if (dt > 0) {
                val v = staticMs[i] + dt
                staticMs[i] = if (v > 60_000L) 60_000L else v
            }
            if (maskCount[i] >= MIN_CELL_INK) maskHits[i]++
        }
        System.arraycopy(cur, 0, prev, 0, cells)
        frames++
    }

    fun isStatic(box: Box): Boolean {
        if (cols == 0 || frames == 0) return false
        val cx0 = (box.left / cell).coerceIn(0, cols - 1)
        val cx1 = ((box.right - 1) / cell).coerceIn(0, cols - 1)
        val cy0 = (box.top / cell).coerceIn(0, rows - 1)
        val cy1 = ((box.bottom - 1) / cell).coerceIn(0, rows - 1)
        var total = 0
        var hot = 0
        for (cy in cy0..cy1) {
            val cyTop = cy * cell
            val cyBot = minOf(cyTop + cell, height)
            val oy0 = max(cyTop, box.top)
            val oy1 = minOf(cyBot, box.bottom)
            if (oy1 <= oy0) continue
            for (cx in cx0..cx1) {
                val cxLeft = cx * cell
                val cxRight = minOf(cxLeft + cell, width)
                val ox0 = max(cxLeft, box.left)
                val ox1 = minOf(cxRight, box.right)
                if (ox1 <= ox0) continue
                val inter = (ox1 - ox0).toLong() * (oy1 - oy0)
                val full = (cxRight - cxLeft).toLong() * (cyBot - cyTop)
                if (inter * 2 < full) continue
                val i = cy * cols + cx
                total++
                val frozen = staticMs[i] >= cfg.staticSuppressMs
                val persistent = frames >= cfg.staticMinFrames &&
                    maskHits[i] * 100 >= (cfg.staticPresenceRatio * 100f).toInt() * frames
                if (frozen || persistent) hot++
            }
        }
        return total > 0 && hot * 100 >= total * 60
    }

    private fun allocate(w: Int, h: Int, c: Int) {
        width = w
        height = h
        cell = c
        cols = (w + c - 1) / c
        rows = (h + c - 1) / c
        val n = cols * rows
        cur = LongArray(n)
        prev = LongArray(n)
        cellPixels = IntArray(n)
        maskCount = IntArray(n)
        staticMs = LongArray(n)
        maskHits = IntArray(n)
        frames = 0
    }

    companion object {
        /** Mean luma change in a cell that counts as "content changed". */
        const val CHANGE_TOL_LUMA = 5
        /** Mask pixels in a cell before it counts as "text here this frame". */
        const val MIN_CELL_INK = 3
    }
}
