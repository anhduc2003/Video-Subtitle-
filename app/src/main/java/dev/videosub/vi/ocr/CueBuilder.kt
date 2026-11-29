package dev.videosub.vi.ocr

import dev.videosub.vi.pipeline.Cue
import dev.videosub.vi.pipeline.CueBox
import dev.videosub.vi.pipeline.SubtitleBox

/** One recognised frame: when it was sampled, the text found, and where the caption was. */
data class OcrSample(
    val timeMs: Long,
    val text: String,
    val box: SubtitleBox? = null,
)

/**
 * Turns per-frame OCR samples into timed cues.
 *
 * OCR runs about four times a second, so a two-second subtitle arrives eight times with small
 * variations. Consecutive samples whose normalised text differs by less than
 * [SIMILARITY_THRESHOLD] are one cue; the cue spans from half a sampling interval before the first
 * sample to half an interval after the last, which recovers the true cue timing from sparse
 * sampling. Cues whose captions sit less than [MERGE_GAP_MS] apart in real time and carry the same
 * text are merged (a flicker in the frame drops one sample).
 *
 * The sampling rate is not a constant — [dev.videosub.vi.pipeline.InputLimits.samplePlan] spends a
 * fixed sample budget, so a long video is sampled sparser than a short one. Because every cue is
 * padded by half an interval at each end, the gap between two cues understates the gap between the
 * two captions by exactly one interval. [build] therefore subtracts the interval before comparing,
 * so the merge rule stays [MERGE_GAP_MS] of real time whatever the rate. A caption seen in a single
 * sample is a real caption, not noise: a 250 ms interjection at 4 fps is one sample and used to be
 * dropped by a fixed floor.
 *
 * Each cue carries the boxes the caption was seen in, so a caption that moves while it is on screen
 * keeps every position instead of one averaged rectangle.
 */
object CueBuilder {

    const val SIMILARITY_THRESHOLD = 0.15f

    /** Two captions less than this apart in real time are one line, not two. */
    const val MERGE_GAP_MS = 500L

    /** A drop-out shorter than this does not end the cue: detection and OCR both lose a frame now and then. */
    const val BLANK_TOLERANCE_MS = 400L

    fun build(samples: List<OcrSample>, intervalMs: Long): List<Cue> {
        if (samples.isEmpty()) return emptyList()
        val half = (intervalMs / 2).coerceAtLeast(1)
        val ordered = samples.sortedBy { it.timeMs }
        val raw = mutableListOf<Cue>()

        var groupText: String? = null
        var groupBoxes = mutableListOf<CueBox>()
        var lastNonBlankMs = 0L
        var firstMs = 0L

        fun closeCue() {
            val text = groupText ?: return
            raw += Cue(
                startMs = firstMs,
                endMs = lastNonBlankMs + half,
                sourceText = text,
                boxes = groupBoxes.toList(),
            )
            groupText = null
            groupBoxes = mutableListOf()
        }

        for (sample in ordered) {
            val text = TextNormalizer.normalize(sample.text).takeIf { TextNormalizer.isPlausible(it) }
            if (text == null) {
                // A single unreadable frame is a drop-out, not the end of the line.
                if (sample.timeMs - lastNonBlankMs > BLANK_TOLERANCE_MS) closeCue()
                continue
            }
            val current = groupText
            if (current == null) {
                groupText = text
                firstMs = (sample.timeMs - half).coerceAtLeast(0)
                lastNonBlankMs = sample.timeMs
            } else if (TextNormalizer.differenceRatio(current, text) <= SIMILARITY_THRESHOLD) {
                lastNonBlankMs = sample.timeMs
            } else {
                closeCue()
                groupText = text
                firstMs = (sample.timeMs - half).coerceAtLeast(0)
                lastNonBlankMs = sample.timeMs
            }
            sample.box?.let { box -> groupBoxes += CueBox(sample.timeMs, box) }
        }
        closeCue()

        // Every cue is padded by half an interval at each end, so a gap measured between cues is one
        // interval shorter than the gap between the captions. Hand the difference back before
        // comparing against a real-time rule.
        return mergeAdjacent(raw, maxGapMs = (MERGE_GAP_MS - intervalMs).coerceAtLeast(0))
            .sortedBy { it.startMs }
    }

    /**
     * Merges adjacent cues that carry the same text across a gap shorter than [MERGE_GAP_MS]. The
     * detector's own cue windows already merge the common case; this catches the one it splits on a
     * one-frame glyph change. These cues are not padded — their ends are the detector's own — so the
     * gap is real time and needs no correction.
     */
    fun mergeSameText(cues: List<Cue>): List<Cue> = mergeAdjacent(cues, MERGE_GAP_MS)

    private fun mergeAdjacent(cues: List<Cue>, maxGapMs: Long): List<Cue> {
        if (cues.size < 2) return cues
        val merged = mutableListOf<Cue>()
        for (cue in cues.sortedBy { it.startMs }) {
            val previous = merged.lastOrNull()
            val gap = previous?.let { cue.startMs - it.endMs }
            if (previous != null && gap != null && gap < maxGapMs &&
                (TextNormalizer.differenceRatio(previous.sourceText, cue.sourceText) <= SIMILARITY_THRESHOLD ||
                    previous.sourceText.contains(cue.sourceText) ||
                    cue.sourceText.contains(previous.sourceText))
            ) {
                val longer = if (cue.sourceText.length > previous.sourceText.length) {
                    cue.sourceText
                } else {
                    previous.sourceText
                }
                merged[merged.lastIndex] = previous.copy(
                    startMs = minOf(previous.startMs, cue.startMs),
                    endMs = maxOf(previous.endMs, cue.endMs),
                    sourceText = longer,
                    boxes = (previous.boxes + cue.boxes).sortedBy { it.timeMs },
                )
            } else {
                merged += cue
            }
        }
        return merged
    }
}
