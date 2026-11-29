package dev.videosub.detect

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Per-frame text localisation.
 *
 * Pipeline: luma -> dark-outline map (separable dilation of the dark mask) -> text mask
 * (bright pixel within [TrackerConfig.outlineRadiusPx] of a dark pixel, with a local
 * gradient floor) -> horizontal runs + union-find -> components -> row-profile bands
 * (the baseline grouping) -> column-gap segments -> line boxes -> stacked lines merged
 * into blocks.
 *
 * All buffers are reused between frames; [analyze] allocates nothing.
 */
internal class FrameAnalyzer(private val cfg: TrackerConfig) {

    var width = 0
        private set
    var height = 0
        private set

    /** Text mask of the frame just analysed, values 0/1. */
    var mask = ByteArray(0)
        private set
    var luma = IntArray(0)
        private set

    // Blocks produced by the last [analyze]: left/top/right/bottom, score, grid signature.
    var blockCount = 0
        private set
    val blockL = IntArray(MAX_BLOCKS)
    val blockT = IntArray(MAX_BLOCKS)
    val blockR = IntArray(MAX_BLOCKS)
    val blockB = IntArray(MAX_BLOCKS)
    val blockScore = FloatArray(MAX_BLOCKS)
    val blockSig = Array(MAX_BLOCKS) { ByteArray(SIG_CELLS) }
    private val blockBoxCache = arrayOfNulls<Box>(MAX_BLOCKS)

    /** Mask pixels over the whole frame. */
    var textPixelCount = 0
        private set

    private var pixelCap = 0
    private var integral = IntArray(0)
    private var localRadius = 24
    private var darkH = ByteArray(0)
    private var nearDark = ByteArray(0)
    private var grad = ShortArray(0)

    // Runs and union-find over runs.
    private var runCount = 0
    private var runCap = 0
    private var parent = IntArray(0)
    private var runStart = IntArray(0)
    private var runEnd = IntArray(0)
    private var runRow = IntArray(0)
    private var runRoot = IntArray(0)
    private var aggX0 = IntArray(0)
    private var aggX1 = IntArray(0)
    private var aggY0 = IntArray(0)
    private var aggY1 = IntArray(0)
    private var aggPix = IntArray(0)
    private var aggEdge = IntArray(0)

    // Compact components of the current frame.
    private var compN = 0
    private var compCap = 0
    private var cX0 = IntArray(0)
    private var cX1 = IntArray(0)
    private var cY0 = IntArray(0)
    private var cY1 = IntArray(0)
    private var cPix = IntArray(0)
    private var cEdge = IntArray(0)

    private var rowInk = IntArray(0)
    private var bandY0 = IntArray(0)
    private var bandY1 = IntArray(0)
    private var bandN = 0
    private var bandScratch = IntArray(0)

    // Lines of the current frame.
    private var lineN = 0
    private val lineL = IntArray(MAX_LINES)
    private val lineT = IntArray(MAX_LINES)
    private val lineR = IntArray(MAX_LINES)
    private val lineB = IntArray(MAX_LINES)
    private val lineScore = FloatArray(MAX_LINES)
    private var segBuf = IntArray(256)

    private var borderEdges = 0
    private var totalEdges = 0

    /** When non-null, [emitSegment] records per-candidate features here (CLI diagnostics). */
    var debugLines: MutableList<String>? = null

    /** When non-null, [compactComponents] records every component and why it was dropped. */
    var debugComponents: MutableList<String>? = null
    private var heightScratch = IntArray(512)

    fun analyze(argb: IntArray, w: Int, h: Int) {
        blockCount = 0
        lineN = 0
        textPixelCount = 0
        if (w <= 0 || h <= 0 || argb.size < w * h) return
        if (w != width || h != height) resize(w, h)
        buildLuma(argb, w, h)
        buildIntegral(w, h)
        buildOutlineMap(w, h)
        buildMask(w, h)
        buildComponents(w, h)
        buildLines(w, h)
        buildBlocks(w, h)
    }

    fun blockBox(i: Int): Box {
        var box = blockBoxCache[i]
        if (box == null || box.left != blockL[i] || box.top != blockT[i] ||
            box.right != blockR[i] || box.bottom != blockB[i]
        ) {
            box = Box(blockL[i], blockT[i], blockR[i], blockB[i])
            blockBoxCache[i] = box
        }
        return box
    }

    private fun resize(w: Int, h: Int) {
        width = w
        height = h
        pixelCap = w * h
        luma = IntArray(pixelCap)
        darkH = ByteArray(pixelCap)
        nearDark = ByteArray(pixelCap)
        mask = ByteArray(pixelCap)
        grad = ShortArray(pixelCap)
        integral = IntArray((w + 1) * (h + 1))
        localRadius = (min(w, h) / 24).coerceIn(8, 48)
        rowInk = IntArray(h)
        bandY0 = IntArray(MAX_BANDS)
        bandY1 = IntArray(MAX_BANDS)
        bandScratch = IntArray(MAX_BANDS)
        bandN = 0
        runCap = 0
        compCap = 0
    }

    // ---------------------------------------------------------------- pixels

    private fun buildLuma(argb: IntArray, w: Int, h: Int) {
        val n = w * h
        val l = luma
        for (i in 0 until n) {
            val p = argb[i]
            l[i] = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
    }

    /** Summed-area table of luma, for the local mean that separates glyphs from their surround. */
    private fun buildIntegral(w: Int, h: Int) {
        val stride = w + 1
        java.util.Arrays.fill(integral, 0, stride, 0)
        val l = luma
        for (y in 0 until h) {
            val rowBase = y * w
            val cur = (y + 1) * stride
            val prev = y * stride
            var run = 0
            integral[cur] = 0
            for (x in 0 until w) {
                run += l[rowBase + x]
                integral[cur + x + 1] = integral[prev + x + 1] + run
            }
        }
    }

    /** Mean luma over a square window of [localRadius], clamped at the frame edges. */
    private fun localMean(x: Int, y: Int): Int {
        val stride = width + 1
        val x0 = max(0, x - localRadius)
        val y0 = max(0, y - localRadius)
        val x1 = min(width, x + localRadius + 1)
        val y1 = min(height, y + localRadius + 1)
        val area = (x1 - x0) * (y1 - y0)
        if (area <= 0) return 0
        val sum = integral[y1 * stride + x1] - integral[y0 * stride + x1] -
            integral[y1 * stride + x0] + integral[y0 * stride + x0]
        return sum / area
    }

    /** Dark-outline map: 1 where a dark pixel is within [radius] rows and columns. */
    private fun buildOutlineMap(w: Int, h: Int) {
        val r = cfg.outlineRadiusPx.coerceIn(0, 4)
        val dark = cfg.darkLuma
        val l = luma
        val dh = darkH
        if (r == 0) {
            for (i in 0 until w * h) dh[i] = if (l[i] < dark) 1 else 0
        } else {
            for (y in 0 until h) {
                val base = y * w
                var cnt = 0
                val hi = min(r, w - 1)
                for (x in 0..hi) if (l[base + x] < dark) cnt++
                for (x in 0 until w) {
                    dh[base + x] = if (cnt > 0) 1 else 0
                    val rem = x - r
                    if (rem >= 0 && l[base + rem] < dark) cnt--
                    val add = x + r + 1
                    if (add < w && l[base + add] < dark) cnt++
                }
            }
        }
        val colCnt = colCount(w)
        java.util.Arrays.fill(colCnt, 0, w, 0)
        val hiRow = min(r, h - 1)
        for (y in 0..hiRow) {
            val base = y * w
            for (x in 0 until w) if (dh[base + x].toInt() != 0) colCnt[x]++
        }
        for (y in 0 until h) {
            val base = y * w
            val nd = nearDark
            for (x in 0 until w) nd[base + x] = if (colCnt[x] > 0) 1 else 0
            val rem = y - r
            if (rem >= 0) {
                val rb = rem * w
                for (x in 0 until w) if (dh[rb + x].toInt() != 0) colCnt[x]--
            }
            val add = y + r + 1
            if (add < h) {
                val ab = add * w
                for (x in 0 until w) if (dh[ab + x].toInt() != 0) colCnt[x]++
            }
        }
    }

    private var colScratch = IntArray(0)

    private fun colCount(w: Int): IntArray {
        if (colScratch.size < w) colScratch = IntArray(w)
        return colScratch
    }

    /** Bright pixels next to a dark outline, with a local gradient floor. */
    private fun buildMask(w: Int, h: Int) {
        val bright = cfg.brightLuma
        val gradThr = cfg.edgeThreshold
        val l = luma
        val g = grad
        val nd = nearDark
        val m = mask
        var ink = 0
        for (y in 0 until h) {
            val base = y * w
            val up = if (y > 0) base - w else base
            val dn = if (y < h - 1) base + w else base
            for (x in 0 until w) {
                val i = base + x
                val v = l[i]
                val gx = abs(v - l[if (x > 0) i - 1 else i])
                val gy = abs(l[up + x] - l[dn + x])
                val gr = gx + gy
                g[i] = gr.toShort()
                // Bright, next to a dark outline, and either an edge, very bright, or clearly
                // lighter than its neighbourhood. The last term keeps bold glyphs solid: the
                // interior of a thick CJK stroke is flat, and a gradient-only test hollows it out,
                // which makes a caption of thick strokes all but disappear.
                val on = if (nd[i].toInt() != 0 && v > bright &&
                    (gr > gradThr || v > 230 || v - localMean(x, y) > 8)
                ) 1 else 0
                m[i] = on.toByte()
                ink += on
            }
        }
        textPixelCount = ink
    }

    // ------------------------------------------------------------ components

    private fun buildComponents(w: Int, h: Int) {
        runCount = 0
        var prevFirst = 0
        val m = mask
        for (y in 0 until h) {
            val curFirst = runCount
            val base = y * w
            var x = 0
            while (x < w) {
                if (m[base + x].toInt() == 0) {
                    x++
                    continue
                }
                val s = x
                while (x + 1 < w && m[base + x + 1].toInt() != 0) x++
                addRun(s, x, y)
                x++
            }
            if (curFirst > prevFirst && runCount > curFirst) mergeRow(prevFirst, curFirst)
            prevFirst = curFirst
        }
        aggregateRuns(w)
        compactComponents()
    }

    private fun addRun(start: Int, end: Int, row: Int) {
        if (runCount == runCap) growRuns(if (runCap == 0) 4096 else runCap * 2)
        val i = runCount
        runStart[i] = start
        runEnd[i] = end
        runRow[i] = row
        parent[i] = i
        runCount = i + 1
    }

    private fun growRuns(newCap: Int) {
        val cap = newCap.coerceAtLeast(64)
        parent = parent.copyOf(cap)
        runStart = runStart.copyOf(cap)
        runEnd = runEnd.copyOf(cap)
        runRow = runRow.copyOf(cap)
        runRoot = runRoot.copyOf(cap)
        aggX0 = aggX0.copyOf(cap)
        aggX1 = aggX1.copyOf(cap)
        aggY0 = aggY0.copyOf(cap)
        aggY1 = aggY1.copyOf(cap)
        aggPix = aggPix.copyOf(cap)
        aggEdge = aggEdge.copyOf(cap)
        runCap = cap
    }

    private fun find(x: Int): Int {
        var r = x
        while (parent[r] != r) {
            parent[r] = parent[parent[r]]
            r = parent[r]
        }
        return r
    }

    private fun union(a: Int, b: Int) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[ra] = rb
    }

    /** Union runs of row y with overlapping runs of the row above (8-connectivity). */
    private fun mergeRow(prevFirst: Int, curFirst: Int) {
        var p = prevFirst
        for (c in curFirst until runCount) {
            val c0 = runStart[c]
            val c1 = runEnd[c]
            while (p < curFirst && runEnd[p] < c0) p++
            var q = p
            while (q < curFirst && runStart[q] <= c1) {
                if (runEnd[q] >= c0) union(c, q)
                q++
            }
        }
    }

    private fun aggregateRuns(w: Int) {
        if (runCount == 0) return
        for (i in 0 until runCount) {
            aggX0[i] = Int.MAX_VALUE
            aggX1[i] = -1
            aggY0[i] = Int.MAX_VALUE
            aggY1[i] = -1
            aggPix[i] = 0
            aggEdge[i] = 0
            runRoot[i] = find(i)
        }
        val gradThr = cfg.edgeThreshold
        val g = grad
        for (i in 0 until runCount) {
            val r = runRoot[i]
            val s = runStart[i]
            val e = runEnd[i]
            val y = runRow[i]
            if (s < aggX0[r]) aggX0[r] = s
            if (e > aggX1[r]) aggX1[r] = e
            if (y < aggY0[r]) aggY0[r] = y
            if (y > aggY1[r]) aggY1[r] = y
            val len = e - s + 1
            aggPix[r] += len
            val base = y * w
            var edges = 0
            for (x in s..e) if (g[base + x] > gradThr) edges++
            aggEdge[r] += edges
        }
    }

    private fun compactComponents() {
        compN = 0
        val dbg = debugComponents
        for (i in 0 until runCount) {
            if (runRoot[i] != i) continue
            val px = aggPix[i]
            val x0 = aggX0[i]
            val x1 = aggX1[i]
            val y0 = aggY0[i]
            val y1 = aggY1[i]
            val cw = x1 - x0 + 1
            val ch = y1 - y0 + 1
            val area = cw * ch
            val reason = when {
                px < MIN_COMPONENT_PIXELS -> "tiny"
                ch < 3 || cw < 2 -> "thin"
                area >= 900 && px * 100 / area > 85 -> "solid"
                ch < 12 && cw > 24 * ch -> "hairline"
                else -> ""
            }
            if (dbg != null) {
                dbg.add(
                    "comp ${x0},${y0},${x1},${y1} w=$cw h=$ch px=$px edges=${aggEdge[i]} " +
                        "fill=${"%.2f".format(if (area > 0) px.toFloat() / area else 0f)} " +
                        if (reason.isEmpty()) "keep" else "drop:$reason"
                )
            }
            if (reason.isNotEmpty()) continue
            addComponent(x0, y0, x1, y1, px, aggEdge[i])
        }
    }

    private fun addComponent(x0: Int, y0: Int, x1: Int, y1: Int, px: Int, edges: Int) {
        if (compN == compCap) {
            val cap = if (compCap == 0) 1024 else compCap * 2
            cX0 = cX0.copyOf(cap)
            cX1 = cX1.copyOf(cap)
            cY0 = cY0.copyOf(cap)
            cY1 = cY1.copyOf(cap)
            cPix = cPix.copyOf(cap)
            cEdge = cEdge.copyOf(cap)
            compCap = cap
        }
        val i = compN
        cX0[i] = x0
        cX1[i] = x1
        cY0[i] = y0
        cY1[i] = y1
        cPix[i] = px
        cEdge[i] = edges
        compN = i + 1
    }

    // ----------------------------------------------------------------- lines

    private fun buildLines(w: Int, h: Int) {
        if (compN == 0) return
        java.util.Arrays.fill(rowInk, 0)
        for (i in 0 until runCount) rowInk[runRow[i]] += runEnd[i] - runStart[i] + 1

        bandN = 0
        val rowThr = max(3, w / 240)
        var y = 0
        while (y < h) {
            if (rowInk[y] < rowThr) {
                y++
                continue
            }
            var y1 = y
            while (y1 + 1 < h && rowInk[y1 + 1] >= rowThr) y1++
            splitBand(y, y1)
            y = y1 + 1
        }
        for (b in 0 until bandN) emitBandLines(b, w)
    }

    /** Split a band at clean low-ink valleys, so stacked lines never fuse into one box. */
    private fun splitBand(y0: Int, y1: Int) {
        if (bandN >= MAX_BANDS || y1 < y0) return
        val hgt = y1 - y0 + 1
        if (hgt < 24) {
            pushBand(y0, y1)
            return
        }
        var bandMax = 0
        for (y in y0..y1) if (rowInk[y] > bandMax) bandMax = rowInk[y]
        if (bandMax <= 0) {
            pushBand(y0, y1)
            return
        }
        val valleyThr = max(2, bandMax / 8)
        var split = -1
        var best = bandMax
        for (y in y0 + 4..y1 - 4) {
            if (rowInk[y] < valleyThr && rowInk[y] < best) {
                best = rowInk[y]
                split = y
            }
        }
        if (split < 0 || split - y0 < 8 || y1 - split < 8) {
            pushBand(y0, y1)
            return
        }
        splitBand(y0, split)
        splitBand(split + 1, y1)
    }

    private fun pushBand(y0: Int, y1: Int) {
        if (bandN >= MAX_BANDS) return
        bandY0[bandN] = y0
        bandY1[bandN] = y1
        bandN++
    }

    private fun emitBandLines(band: Int, w: Int) {
        val y0 = bandY0[band]
        val y1 = bandY1[band]
        if (y1 - y0 + 1 < max(5, cfg.minBoxHeightPx - 5)) return
        if (segBuf.size < compN) segBuf = IntArray(compN)
        var n = 0
        for (i in 0 until compN) {
            val cy = cY0[i] + cY1[i]
            if (cy >= 2 * y0 && cy <= 2 * y1) segBuf[n++] = i
        }
        if (n == 0) return
        // A single caption line cannot hold hundreds of glyph fragments; a band that does is
        // textured scene content, and sorting it would not be worth the time.
        if (n > MAX_SEGMENT_COMPONENTS) return
        insertionSortByX(segBuf, n)
        val splitGap = max(24, 2 * (y1 - y0 + 1))
        var s = 0
        while (s < n && lineN < MAX_LINES) {
            var e = s
            var maxX1 = cX1[segBuf[s]]
            while (e + 1 < n && cX0[segBuf[e + 1]] - maxX1 <= splitGap) {
                e++
                if (cX1[segBuf[e]] > maxX1) maxX1 = cX1[segBuf[e]]
            }
            emitSegment(segBuf, s, e, y0, y1)
            s = e + 1
        }
    }

    private fun insertionSortByX(idx: IntArray, n: Int) {
        for (i in 1 until n) {
            val v = idx[i]
            val key = cX0[v]
            var j = i - 1
            while (j >= 0 && cX0[idx[j]] > key) {
                idx[j + 1] = idx[j]
                j--
            }
            idx[j + 1] = v
        }
    }

    private fun emitSegment(
        idx: IntArray,
        from: Int,
        to: Int,
        bandY0: Int,
        bandY1: Int,
        depth: Int = 0,
        densityFloor: Float = 0f,
    ) {
        var x0 = Int.MAX_VALUE
        var x1 = -1
        var yTop = Int.MAX_VALUE
        var yBot = -1
        var ink = 0
        var edges = 0
        for (k in from..to) {
            val i = idx[k]
            if (cX0[i] < x0) x0 = cX0[i]
            if (cX1[i] > x1) x1 = cX1[i]
            if (cY0[i] < yTop) yTop = cY0[i]
            if (cY1[i] > yBot) yBot = cY1[i]
            ink += cPix[i]
            edges += cEdge[i]
        }
        if (x1 <= x0 || yBot <= yTop) return
        val box = Box(x0, yTop, x1 + 1, yBot + 1)
        val area = box.area()
        if (area <= 0) return
        val comps = to - from + 1
        val density = ink.toFloat() / area
        val aspect = box.width.toFloat() / box.height
        // Thin, anti-aliased or partly dim captions produce many small fragments across a wide
        // line: that structure is itself evidence of text, so such lines get a lower ink floor.
        val manyFragments = comps >= 8 && box.width >= 100
        val minDensity = max(densityFloor, if (area > 300 && !manyFragments) MIN_TEXT_DENSITY else 0.02f)
        val alignDev = baselineDeviation(idx, from, to, box)
        edgeBorderStats(box)
        val borderFrac = if (totalEdges > 0) borderEdges.toFloat() / totalEdges else 1f

        val reason = when {
            box.width < cfg.minBoxWidthPx -> "narrow"
            // Subtitle glyphs are never a sliver of the frame: a relative floor plus the absolute
            // one removes the small compact highlights that otherwise pass every structure test.
            box.height < max(cfg.minBoxHeightPx.toFloat(), height * MIN_BOX_HEIGHT_RATIO) -> "flat"
            // A single line of text never takes a large share of the frame; a tall "line" is a
            // bright scene region that happens to carry contrast.
            box.height > max(LINE_HEIGHT_FLOOR, height * LINE_HEIGHT_RATIO) -> "tall"
            density < minDensity -> "sparse"
            density > SOLID_DENSITY -> "solid"
            aspect < 0.25f || aspect > 26f -> "aspect"
            alignDev > (if (manyFragments) 0.6f else 0.45f) * box.height -> "align"
            totalEdges > 30 && borderFrac > 0.80f && area > 250 -> "border"
            scoreLine(box, ink, edges, comps, alignDev) < cfg.minScore -> "score"
            else -> "keep"
        }
        val dbg = debugLines
        if (dbg != null) {
            val medianH = medianComponentHeight(idx, from, to)
            dbg.add(
                "line ${box.left},${box.top},${box.right},${box.bottom} comps=$comps ink=$ink " +
                    "dens=${"%.2f".format(density)} border=${"%.2f".format(borderFrac)} " +
                    "align=${"%.1f".format(alignDev)} medH=$medianH " +
                    "score=${"%.2f".format(scoreLine(box, ink, edges, comps, alignDev))} $reason"
            )
        }
        if (reason == "sparse" && depth < 2 && to > from) {
            // A sparse segment is often one glyph joined to unrelated faint pixels by a wide gap:
            // split at the widest internal gap and re-test the halves, rather than dropping both.
            var gapAt = -1
            var gapMax = 0
            var reach = cX1[idx[from]]
            for (k in from + 1..to) {
                val g = cX0[idx[k]] - reach
                if (g > gapMax) {
                    gapMax = g
                    gapAt = k
                }
                if (cX1[idx[k]] > reach) reach = cX1[idx[k]]
            }
            val minGap = (bandY1 - bandY0 + 1) * 3 / 4
            if (gapAt > from && gapMax >= minGap) {
                emitSegment(idx, from, gapAt - 1, bandY0, bandY1, depth + 1, SPLIT_DENSITY)
                emitSegment(idx, gapAt, to, bandY0, bandY1, depth + 1, SPLIT_DENSITY)
                return
            }
        }
        if (reason != "keep") return
        if (lineN >= MAX_LINES) return
        lineL[lineN] = box.left
        lineT[lineN] = box.top
        lineR[lineN] = box.right
        lineB[lineN] = box.bottom
        lineScore[lineN] = scoreLine(box, ink, edges, comps, alignDev)
        lineN++
    }

    private fun edgeBorderStats(box: Box) {
        val b = 2
        val q = cfg.edgeThreshold
        val g = grad
        var border = 0
        var total = 0
        for (y in box.top until box.bottom) {
            val base = y * width
            val nearTopBottom = (y - box.top) < b || (box.bottom - 1 - y) < b
            for (x in box.left until box.right) {
                if (g[base + x] > q) {
                    total++
                    if (nearTopBottom || (x - box.left) < b || (box.right - 1 - x) < b) border++
                }
            }
        }
        borderEdges = border
        totalEdges = total
    }

    private fun scoreLine(box: Box, ink: Int, edges: Int, comps: Int, alignDev: Float): Float {
        val area = box.area().toFloat()
        val density = ink / area
        val edgeDensity = if (ink > 0) edges.toFloat() / ink else 0f
        val borderFrac = if (totalEdges > 0) borderEdges.toFloat() / totalEdges else 1f

        val sEdge = clamp01((edgeDensity - 0.10f) / 0.45f)
        val sBorder = 1f - clamp01((borderFrac - 0.50f) / 0.36f)
        val sDensity = when {
            density < 0.06f -> clamp01(density / 0.06f)
            density < 0.45f -> 1f
            else -> clamp01((SOLID_DENSITY - density) / (SOLID_DENSITY - 0.45f))
        }
        val sAlign = 1f - clamp01((alignDev / box.height - 0.15f) / 0.35f)
        val aspect = box.width.toFloat() / box.height
        val sAspect = when {
            aspect < 0.8f -> clamp01((aspect - 0.2f) / 0.6f)
            aspect > 16f -> clamp01((24f - aspect) / 8f)
            else -> 1f
        }
        val sSize = when {
            box.height < cfg.minBoxHeightPx -> clamp01((box.height - 4f) / (cfg.minBoxHeightPx - 4f))
            box.height > height * 0.28f -> 0f
            else -> 1f
        }
        val sComps = when {
            comps >= 4 -> 1f
            comps == 3 -> 0.94f
            else -> 0.82f
        }
        return 0.24f * sEdge + 0.18f * sBorder + 0.16f * sDensity + 0.14f * sAlign +
            0.10f * sAspect + 0.10f * sSize + 0.08f * sComps
    }

    private fun medianComponentHeight(idx: IntArray, from: Int, to: Int): Int {
        val n = min(to - from + 1, heightScratch.size)
        for (k in 0 until n) heightScratch[k] = cY1[idx[from + k]] - cY0[idx[from + k]] + 1
        for (i in 1 until n) {
            val v = heightScratch[i]
            var j = i - 1
            while (j >= 0 && heightScratch[j] > v) {
                heightScratch[j + 1] = heightScratch[j]
                j--
            }
            heightScratch[j + 1] = v
        }
        return if (n == 0) 0 else heightScratch[n / 2]
    }

    /** True when most glyph shapes in the segment are about the same height. */
    private fun heightsConsistent(idx: IntArray, from: Int, to: Int, medianH: Int): Boolean {
        if (medianH <= 0) return false
        var ok = 0
        var n = 0
        for (k in from..to) {
            val i = idx[k]
            val hh = cY1[i] - cY0[i] + 1
            if (hh >= 0.45f * medianH && hh <= 1.9f * medianH) ok++
            n++
        }
        return ok * 10 >= n * 6
    }

    /** Mean distance of glyph centres from the line centre, in pixels. */
    private fun baselineDeviation(idx: IntArray, from: Int, to: Int, box: Box): Float {
        val lineCenter2 = box.top + box.bottom
        var sum = 0L
        var n = 0
        for (k in from..to) {
            val i = idx[k]
            sum += absInt(cY0[i] + cY1[i] + 1 - lineCenter2)
            n++
        }
        return if (n == 0) 0f else sum.toFloat() / n
    }

    // ---------------------------------------------------------------- blocks

    private fun buildBlocks(w: Int, h: Int) {
        if (lineN == 0) return
        sortLinesByTop()
        var i = 0
        while (i < lineN && blockCount < MAX_BLOCKS) {
            var j = i
            var top = lineT[i]
            var bot = lineB[i]
            var left = lineL[i]
            var right = lineR[i]
            var score = lineScore[i]
            var lines = 1
            while (j + 1 < lineN && lines < cfg.maxLinesPerCue) {
                val nl = j + 1
                val gap = lineT[nl] - bot
                val blockH = bot - top
                val nextH = lineB[nl] - lineT[nl]
                // Only lines of similar height stack into one caption; a caption line next to a
                // tall bright scene region is not a second line of the same caption.
                if (absInt(blockH - nextH) > 0.8f * max(blockH, nextH)) break
                if (gap > (cfg.lineMergeRatios * min(blockH, nextH)).toInt()) break
                val overlap = min(right, lineR[nl]) - max(left, lineL[nl])
                if (overlap <= 0) break
                j = nl
                top = min(top, lineT[nl])
                bot = max(bot, lineB[nl])
                left = min(left, lineL[nl])
                right = max(right, lineR[nl])
                score = max(score, lineScore[nl])
                lines++
            }
            val box = Box(left, top, right, bot)
            val k = blockCount
            blockL[k] = box.left
            blockT[k] = box.top
            blockR[k] = box.right
            blockB[k] = box.bottom
            blockScore[k] = score
            computeSignature(k, w)
            blockCount++
            i = j + 1
        }
    }

    private fun sortLinesByTop() {
        for (i in 1 until lineN) {
            val tl = lineL[i]
            val tt = lineT[i]
            val tr = lineR[i]
            val tb = lineB[i]
            val ts = lineScore[i]
            var j = i - 1
            while (j >= 0 && lineT[j] > tt) {
                lineL[j + 1] = lineL[j]
                lineT[j + 1] = lineT[j]
                lineR[j + 1] = lineR[j]
                lineB[j + 1] = lineB[j]
                lineScore[j + 1] = lineScore[j]
                j--
            }
            lineL[j + 1] = tl
            lineT[j + 1] = tt
            lineR[j + 1] = tr
            lineB[j + 1] = tb
            lineScore[j + 1] = ts
        }
    }

    /** 8x4 ink-coverage grid over the block, used to tell "same text" from "new text". */
    private fun computeSignature(k: Int, w: Int) {
        val sig = blockSig[k]
        val left = blockL[k]
        val top = blockT[k]
        val bw = blockR[k] - left
        val bh = blockB[k] - top
        if (bw <= 0 || bh <= 0) {
            java.util.Arrays.fill(sig, 0)
            return
        }
        val m = mask
        for (gy in 0 until SIG_ROWS) {
            val y0 = top + gy * bh / SIG_ROWS
            val y1 = top + (gy + 1) * bh / SIG_ROWS
            for (gx in 0 until SIG_COLS) {
                val x0 = left + gx * bw / SIG_COLS
                val x1 = left + (gx + 1) * bw / SIG_COLS
                var cells = 0
                var on = 0
                for (y in y0 until y1) {
                    val base = y * w
                    for (x in x0 until x1) {
                        if (m[base + x].toInt() != 0) on++
                        cells++
                    }
                }
                sig[gy * SIG_COLS + gx] = if (cells == 0) 0 else (on * 255 / cells).toByte()
            }
        }
    }

    /**
     * Distance between the glyphs of this frame and the previous sample, 0 = identical ink.
     *
     * Normalised by the ink involved (Jaccard distance) rather than by box area: a thin, dim
     * caption covers a few percent of its box, and an area-normalised distance would call a new
     * line "the same text". Both an unshifted and a movement-aligned comparison are taken, so a
     * caption that really moved still counts as one line while detector jitter in the box edges
     * does not.
     */
    fun contentDiff(
        otherMask: ByteArray,
        otherBox: Box,
        otherW: Int,
        box: Box,
        w: Int,
    ): Float {
        val direct = regionDiff(otherMask, otherBox, otherW, box, w, 0, 0, intersectionOf(box, otherBox))
        if (direct <= IMMEDIATE_SAME) return direct
        val dx = box.left - otherBox.left
        val dy = box.top - otherBox.top
        if (dx == 0 && dy == 0) return direct
        val shifted = regionDiff(otherMask, otherBox, otherW, box, w, dx, dy, box)
        return min(direct, shifted)
    }

    private fun intersectionOf(a: Box, b: Box): Box {
        val l = max(a.left, b.left)
        val t = max(a.top, b.top)
        val r = min(a.right, b.right)
        val btm = min(a.bottom, b.bottom)
        return if (r <= l || btm <= t) Box(0, 0, 0, 0) else Box(l, t, r, btm)
    }

    private fun regionDiff(
        otherMask: ByteArray,
        otherBox: Box,
        otherW: Int,
        box: Box,
        w: Int,
        dx: Int,
        dy: Int,
        region: Box,
    ): Float {
        if (region.width <= 0 || region.height <= 0) return 1f
        var xor = 0
        var either = 0
        for (y in region.top until region.bottom) {
            val curBase = y * w
            val oy = y - dy
            if (oy < 0 || oy >= height) continue
            val outBase = oy * otherW
            for (x in region.left until region.right) {
                val ox = x - dx
                if (ox < 0 || ox >= otherW) continue
                val cur = mask[curBase + x].toInt() != 0
                val prev = otherMask[outBase + ox].toInt() != 0
                if (cur != prev) xor++
                if (cur || prev) either++
            }
        }
        return if (either < MIN_INK_FOR_DIFF) DIFF_WHEN_EMPTY else xor.toFloat() / either
    }

    companion object {
        const val MAX_LINES = 48
        const val MIN_BOX_HEIGHT_RATIO = 0.017f
        const val SPLIT_DENSITY = 0.15f
        const val LINE_HEIGHT_FLOOR = 70f
        const val LINE_HEIGHT_RATIO = 0.12f
        const val MAX_SEGMENT_COMPONENTS = 400
        const val MAX_BLOCKS = 12
        const val MAX_BANDS = 256
        const val SIG_COLS = 8
        const val SIG_ROWS = 4
        const val SIG_CELLS = SIG_COLS * SIG_ROWS
        const val MIN_COMPONENT_PIXELS = 6

        /** Above this ink/area ratio a region is a solid graphic, not glyphs. */
        const val SOLID_DENSITY = 0.66f

        /** Below this ink/area ratio a box is an outline or a thin graphic, not glyphs. */
        const val MIN_TEXT_DENSITY = 0.10f

        /** Too little ink in both samples to compare glyphs at all. */
        const val MIN_INK_FOR_DIFF = 40

        /** Below this distance two samples are the same caption; skip the movement check. */
        const val IMMEDIATE_SAME = 0.20f
        const val DIFF_WHEN_EMPTY = 0.6f
    }
}
