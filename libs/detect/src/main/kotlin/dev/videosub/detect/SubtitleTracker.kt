package dev.videosub.detect

import kotlin.math.max

/**
 * Position-free subtitle cue tracker.
 *
 * Feed sampled frames (ARGB_8888 int pixels) with their timestamps; get back cues whose boxes
 * follow the caption wherever it sits and however it moves. The tracker analyses at most
 * [TrackerConfig.sampleFps] frames per second: frames that arrive sooner are skipped, so a
 * 30 fps caller can pass every frame.
 */
class SubtitleTracker(private val config: TrackerConfig = TrackerConfig()) {

    private val analyzer = FrameAnalyzer(config)
    private val staticMap = StaticMap(config)

    private val cues = ArrayList<Cue>(8)
    private var prevMask = ByteArray(0)
    private var prevW = 0
    private var prevH = 0
    private var prevSampleMs = Long.MIN_VALUE

    private var lastAnalyzedMs = Long.MIN_VALUE
    private var intervalMs = max(20L, 1000L / max(1, config.sampleFps))
    private val minSampleGapMs = max(20L, (1000.0 / max(1, config.sampleFps) * 0.75).toLong())

    private var framesSeen = 0L
    private var framesAnalyzed = 0L
    private var framesWithText = 0L
    private var cuesEmitted = 0
    private var scoreSum = 0.0
    private var scoreCount = 0L

    // Last analysed frame, kept as primitives so lastFrameStats() allocates only when asked.
    private var lastTimeMs = 0L
    private var lastAnalyzed = false
    private var lastCandidateBlocks = 0
    private var lastSuppressedBlocks = 0
    private var lastTextPixels = 0
    private val lastBlockBox = arrayOfNulls<Box>(FrameAnalyzer.MAX_BLOCKS)
    private val lastBlockScore = FloatArray(FrameAnalyzer.MAX_BLOCKS)
    private var lastBlockCount = 0

    private val blockIdx = IntArray(FrameAnalyzer.MAX_BLOCKS)

    /** When non-null, association decisions are appended here (CLI diagnostics). */
    internal var debugTrace: MutableList<String>? = null
    private var nextCueId = 0

    fun reset() {
        cues.clear()
        staticMap.reset()
        prevW = 0
        prevH = 0
        prevSampleMs = Long.MIN_VALUE
        lastAnalyzedMs = Long.MIN_VALUE
        intervalMs = max(20L, 1000L / max(1, config.sampleFps))
        framesSeen = 0
        framesAnalyzed = 0
        framesWithText = 0
        cuesEmitted = 0
        scoreSum = 0.0
        scoreCount = 0
        lastTimeMs = 0
        lastAnalyzed = false
        lastCandidateBlocks = 0
        lastSuppressedBlocks = 0
        lastTextPixels = 0
        lastBlockCount = 0
    }

    /** Feed one frame in ARGB_8888 layout. Returns cues that finished before [timestampMs]. */
    fun accept(argb: IntArray, width: Int, height: Int, timestampMs: Long): List<CueTrack> {
        if (width <= 0 || height <= 0 || argb.size < width * height) return emptyList()
        framesSeen++
        lastTimeMs = timestampMs

        if (config.throttleToSampleFps && lastAnalyzedMs != Long.MIN_VALUE) {
            val since = timestampMs - lastAnalyzedMs
            if (since in 0 until minSampleGapMs) {
                lastAnalyzed = false
                return drainReady(timestampMs)
            }
        }

        var dt = 0L
        if (lastAnalyzedMs != Long.MIN_VALUE) {
            dt = (timestampMs - lastAnalyzedMs).coerceIn(0L, 2000L)
            if (dt >= 20L) intervalMs = dt
        }
        val half = (intervalMs / 2).coerceIn(10L, 500L)

        analyzer.analyze(argb, width, height)
        if (analyzer.width != width || analyzer.height != height) {
            // Degenerate frame rejected by the analyser; nothing to associate.
            lastAnalyzed = false
            return drainReady(timestampMs)
        }
        staticMap.update(analyzer.luma, analyzer.mask, width, height, dt)

        lastAnalyzed = true
        lastCandidateBlocks = analyzer.blockCount
        lastSuppressedBlocks = 0
        lastTextPixels = analyzer.textPixelCount
        lastBlockCount = 0

        var n = 0
        for (i in 0 until analyzer.blockCount) {
            val box = analyzer.blockBox(i)
            if (staticMap.isStatic(box)) {
                lastSuppressedBlocks++
                continue
            }
            blockIdx[n++] = i
        }
        if (n > 0) framesWithText++

        associate(timestampMs, half, n)

        for (i in 0 until n) {
            val b = blockIdx[i]
            lastBlockBox[lastBlockCount] = analyzer.blockBox(b)
            lastBlockScore[lastBlockCount] = analyzer.blockScore[b]
            lastBlockCount++
        }

        // Keep this frame's mask for the next sample's content comparison.
        val px = width * height
        if (prevMask.size != px) prevMask = ByteArray(px)
        System.arraycopy(analyzer.mask, 0, prevMask, 0, px)
        prevW = width
        prevH = height
        prevSampleMs = timestampMs
        lastAnalyzedMs = timestampMs
        framesAnalyzed++

        return drainReady(timestampMs)
    }

    /** End of stream: returns every cue still open. */
    fun finish(): List<CueTrack> {
        val half = (intervalMs / 2).coerceIn(10L, 500L)
        val out = ArrayList<CueTrack>(cues.size)
        for (c in cues) {
            if (!c.closed) {
                c.closed = true
                c.endMs = c.lastSeenMs + half
            }
            val track = c.toTrack(config, analyzer.width, analyzer.height)
            if (track != null) {
                out.add(track)
                cuesEmitted++
                scoreSum += c.score
                scoreCount++
            }
        }
        cues.clear()
        out.sortBy { it.startMs }
        return out
    }

    /** What the tracker saw in the last frame it analysed. */
    fun lastFrameStats(): FrameStats {
        if (!lastAnalyzed) return FrameStats(lastTimeMs, false, emptyList(), 0, 0, 0)
        val blocks = ArrayList<TextBlock>(lastBlockCount)
        for (i in 0 until lastBlockCount) {
            val box = lastBlockBox[i] ?: continue
            blocks.add(TextBlock(box, lastBlockScore[i]))
        }
        return FrameStats(
            timeMs = lastTimeMs,
            analyzed = true,
            blocks = blocks,
            candidateBlocks = lastCandidateBlocks,
            suppressedBlocks = lastSuppressedBlocks,
            textPixels = lastTextPixels,
        )
    }

    /** Whole-stream counters, for the "no readable subtitles found" message. */
    fun session(): SessionStats = SessionStats(
        framesSeen = framesSeen,
        framesAnalyzed = framesAnalyzed,
        framesWithText = framesWithText,
        cuesEmitted = cuesEmitted,
        meanBestScore = if (scoreCount == 0L) 0f else (scoreSum / scoreCount).toFloat(),
    )

    // ------------------------------------------------------------- association

    private fun associate(ts: Long, half: Long, nBlocks: Int) {
        var used = 0L

        // 1. Match open cues to this frame's blocks first: same glyphs in the same neighbourhood.
        //    Matching before any closure means a caption survives a sample where detection dropped
        //    out, and a cue only ends on a verified absence.
        for (ci in cues.indices) {
            val c = cues[ci]
            if (c.closed) continue
            var bestBlock = -1
            var bestScore = -1f
            for (k in 0 until nBlocks) {
                if ((used shr k) and 1L != 0L) continue
                val blockId = blockIdx[k]
                val box = analyzer.blockBox(blockId)
                if (!near(c.lastBox, box)) continue
                if (!sameText(c, blockId)) continue
                val s = c.lastBox.iou(box) * 2f + (1f - c.lastBox.centerDistanceTo(box) / (analyzer.width + analyzer.height))
                if (s > bestScore) {
                    bestScore = s
                    bestBlock = k
                }
            }
            if (bestBlock >= 0) {
                used = used or (1L shl bestBlock)
                val blockId = blockIdx[bestBlock]
                val box = analyzer.blockBox(blockId)
                copySignature(c, blockId)
                c.lastBox = box
                c.lastSeenMs = ts
                c.endMs = ts + half
                c.boxes.add(TimedBox(ts, box))
                c.score = max(c.score, analyzer.blockScore[blockId])
                debugTrace?.add("$ts match #${c.id} box=$box")
            }
        }

        // 2. An unmatched cue whose own place now holds different glyphs is over: new caption.
        for (ci in cues.indices) {
            val c = cues[ci]
            if (c.closed || c.lastSeenMs == ts) continue
            for (k in 0 until nBlocks) {
                if ((used shr k) and 1L != 0L) continue
                val box = analyzer.blockBox(blockIdx[k])
                if (box.overlapOfSmaller(c.lastBox) >= 0.5f) {
                    c.closed = true
                    c.endMs = c.lastSeenMs + half
                    debugTrace?.add("$ts close-changed #${c.id} end=${c.endMs} new=$box")
                    break
                }
            }
        }

        // 3. Cues this frame left unmatched end once their silence passes maxGapMs. They stay
        //    listed for one more merge window so an identical caption can resume them.
        for (i in cues.indices) {
            val c = cues[i]
            if (c.closed || c.lastSeenMs == ts) continue
            if (ts - c.lastSeenMs > config.maxGapMs) {
                c.closed = true
                c.endMs = c.lastSeenMs + half
                debugTrace?.add("$ts close-stale #${c.id} end=${c.endMs}")
            }
        }

        // 4. Leftover blocks: resume a just-closed cue with the same glyphs, else open a cue.
        for (k in 0 until nBlocks) {
            if ((used shr k) and 1L != 0L) continue
            val blockId = blockIdx[k]
            val box = analyzer.blockBox(blockId)
            var resumed: Cue? = null
            for (c in cues) {
                if (!c.closed) continue
                if (canResume(c, blockId, ts, half)) {
                    resumed = c
                    break
                }
            }
            if (resumed != null) {
                resumed.closed = false
                resumed.boxes.add(TimedBox(ts, box))
                resumed.lastBox = box
                copySignature(resumed, blockId)
                resumed.lastSeenMs = ts
                resumed.endMs = ts + half
                resumed.score = max(resumed.score, analyzer.blockScore[blockId])
                debugTrace?.add("$ts resume #${resumed.id} box=$box")
            } else {
                val c = Cue(nextCueId++, ts - half, box, analyzer.blockSig[blockId].copyOf(), ts)
                c.endMs = ts + half
                c.score = analyzer.blockScore[blockId]
                c.boxes.add(TimedBox(ts, box))
                cues.add(c)
                debugTrace?.add("$ts new #${c.id} box=$box")
            }
        }
    }

    private fun copySignature(c: Cue, blockId: Int) {
        val src = analyzer.blockSig[blockId]
        if (c.sig.size != src.size) c.sig = src.copyOf() else src.copyInto(c.sig)
    }

    private fun near(a: Box, b: Box): Boolean {
        if (a.overlapOfSmaller(b) >= 0.35f) return true
        if (a.iou(b) >= 0.2f) return true
        return a.centerDistanceTo(b) <= config.motionTolerancePx
    }

    /** True when the block at [blockId] shows the same glyphs as the cue's last sample. */
    private fun sameText(c: Cue, blockId: Int): Boolean {
        val immediate = c.lastSeenMs == prevSampleMs && prevSampleMs != Long.MIN_VALUE &&
            prevW == analyzer.width && prevH == analyzer.height
        if (immediate) {
            val box = analyzer.blockBox(blockId)
            val diff = analyzer.contentDiff(prevMask, c.lastBox, prevW, box, analyzer.width)
            return diff <= FRAME_CONTENT_TOLERANCE
        }
        return sameSignature(c.sig, analyzer.blockSig[blockId], config.contentTolerance)
    }

    /** Merge rule: identical-looking caption, same neighbourhood, padded gap within maxGapMs. */
    private fun canResume(c: Cue, blockId: Int, ts: Long, half: Long): Boolean {
        val box = analyzer.blockBox(blockId)
        val nearEnough = c.lastBox.iou(box) >= 0.2f ||
            c.lastBox.overlapOfSmaller(box) >= 0.4f ||
            c.lastBox.centerDistanceTo(box) <= config.motionTolerancePx
        if (!nearEnough) return false
        if (!sameText(c, blockId)) return false
        return ts - half - c.endMs <= config.maxGapMs
    }

    private fun drainReady(ts: Long): List<CueTrack> {
        var out: ArrayList<CueTrack>? = null
        var i = 0
        while (i < cues.size) {
            val c = cues[i]
            if (c.closed && c.endMs + config.maxGapMs < ts) {
                cues.removeAt(i)
                val track = c.toTrack(config, analyzer.width, analyzer.height)
                if (track != null) {
                    if (out == null) out = ArrayList(4)
                    out.add(track)
                    cuesEmitted++
                    scoreSum += c.score
                    scoreCount++
                }
            } else {
                i++
            }
        }
        return out ?: emptyList()
    }

    // -------------------------------------------------------------------- cue

    private class Cue(
        val id: Int,
        val startMs: Long,
        var lastBox: Box,
        var sig: ByteArray,
        var lastSeenMs: Long,
    ) {
        val boxes = ArrayList<TimedBox>(8)
        var endMs: Long = lastSeenMs
        var closed = false
        var score: Float = 0f

        fun toTrack(config: TrackerConfig, frameW: Int, frameH: Int): CueTrack? {
            if (boxes.isEmpty()) return null
            if (endMs - startMs < config.minCueMs) return null
            var union = boxes[0].box
            for (i in 1 until boxes.size) union = union.union(boxes[i].box)
            val padY = max(config.minBoxHeightPx / 3, (union.height * config.stableBoxPaddingRatio).toInt())
            val padX = max(2, padY / 2)
            val stable = if (frameW > 0 && frameH > 0) {
                union.padAll(padX, padY).clampTo(frameW, frameH)
            } else {
                union
            }
            val start = if (startMs < 0L) 0L else startMs
            val end = if (endMs < start) start else endMs
            return CueTrack(start, end, boxes, stable)
        }
    }

    private companion object {
        /**
         * Jaccard distance between the glyph masks of two samples that still counts as one
         * caption. Identical text re-encoded by the video codec sits around 0.1-0.25; a new
         * line of text lands at 0.5 and above.
         */
        const val FRAME_CONTENT_TOLERANCE = 0.42f
    }
}
