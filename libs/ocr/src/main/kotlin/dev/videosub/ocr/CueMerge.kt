package dev.videosub.ocr

/*
 * Ported from CapCap — https://github.com/notepower2k1/CapCap (Apache-2.0),
 * `app/ocr_processor.py`: `_merge_adjacent` and `_texts_equal`.
 *
 * Re-expressed in Kotlin: the technique, not the code. Attribution and the full licence notice
 * are in libs/ocr/THIRD-PARTY.md.
 */

/** One subtitle cue as the frame loop produced it: when it was on screen, and what it said. */
data class OcrCue(val startMs: Long, val endMs: Long, val text: String) {
    val durationMs: Long get() = endMs - startMs
}

/**
 * Merges cues that a frame-by-frame reader split in two even though they are one caption.
 *
 * Reading sampled frames produces one run of identical text per caption, so most of the work is
 * already done before this runs. What is left is the failure the sampler cannot avoid: the caption
 * changed by a character between frames (a full stop appearing, one glyph flickering under a
 * compression block), which ends the run, and the next run restarts with the corrected text. Two
 * runs, one caption.
 *
 * The rule is deliberately narrow. A gap of at most [MAX_GAP_MS] and either the same text, a
 * character-level similarity of at least [SIMILARITY_THRESHOLD] on two non-short lines, or one text
 * contained in the other when the longer one is a real sentence. Anything else stays two cues: a
 * merger that guesses will happily swallow a genuinely new line, and a lost cue is worse than a
 * duplicate one.
 *
 * The similarity measure is Ratcliff/Obershelp — the ratio Python's `difflib.SequenceMatcher` reports,
 * which is what the source project calibrated 0.85 against. Levenshtein would be a different number on
 * the same pair (0.857 against 0.923 on an insertion into a six-character line), so it would silently
 * change which cues merge.
 */
object CueMerge {

    /** Two cues closer than this may be the same caption interrupted by one bad frame. */
    const val MAX_GAP_MS = 500L

    /** Character similarity at or above which two non-short lines are the same caption. */
    const val SIMILARITY_THRESHOLD = 0.85f

    /** Fuzzy comparison needs more than three characters on both sides to mean anything. */
    const val MIN_FUZZY_LENGTH = 4

    /** True when two parallel readings found exactly the same lines in the same order. */
    fun sameText(a: List<String>, b: List<String>): Boolean =
        a.size == b.size && a.indices.all { a[it] == b[it] }

    /**
     * Merges [cues] left to right. Order is preserved; a merged cue keeps the earlier start, the later
     * end and the longer text, which is the reading that lost fewer characters. Blank text is dropped.
     */
    fun merge(
        cues: List<OcrCue>,
        maxGapMs: Long = MAX_GAP_MS,
        similarityThreshold: Float = SIMILARITY_THRESHOLD,
    ): List<OcrCue> {
        if (cues.isEmpty()) return emptyList()
        val merged = ArrayList<OcrCue>(cues.size)
        var current = cues.first().let { it.copy(text = tidy(it.text)) }
        for (cue in cues.drop(1)) {
            val next = cue.copy(text = tidy(cue.text))
            if (next.text.isEmpty()) continue
            val matches = next.startMs - current.endMs <= maxGapMs && isSameCaption(current.text, next.text, similarityThreshold)
            if (matches) {
                current = OcrCue(
                    startMs = current.startMs,
                    endMs = maxOf(current.endMs, next.endMs),
                    text = if (next.text.length > current.text.length) next.text else current.text,
                )
            } else {
                if (current.text.isNotEmpty()) merged += current
                current = next
            }
        }
        if (current.text.isNotEmpty()) merged += current
        return merged
    }

    /** Ratcliff/Obershelp similarity of two strings, in `[0, 1]`: matched characters over their total. */
    fun similarity(a: String, b: String): Float {
        val total = a.length + b.length
        if (total == 0) return 1f
        return 2f * matchingCharacters(a, b) / total
    }

    private fun isSameCaption(left: String, right: String, threshold: Float): Boolean {
        if (left == right) return true
        if (left.length >= MIN_FUZZY_LENGTH && right.length >= MIN_FUZZY_LENGTH) {
            return similarity(left, right) >= threshold
        }
        return left.length > MIN_FUZZY_LENGTH - 1 &&
            right.length <= left.length &&
            left.contains(right)
    }

    /**
     * `difflib.SequenceMatcher.get_matching_blocks()`: recursively take the longest matching block,
     * then the longest block in each side that is left over. Junk elements and the popular-element
     * shortcut are not implemented because they only engage for a sequence of 200 elements or more,
     * which a subtitle cue never reaches, and both change the ratio when they do.
     */
    private fun matchingCharacters(a: String, b: String): Int {
        val positions = HashMap<Char, MutableList<Int>>()
        for (j in b.indices) positions.getOrPut(b[j]) { ArrayList() } += j
        var matched = 0
        val queue = ArrayDeque<List<Int>>()
        queue.addLast(listOf(0, a.length, 0, b.length))
        while (queue.isNotEmpty()) {
            val (aLo, aHi, bLo, bHi) = queue.removeLast()
            val best = longestMatch(a, b, aLo, aHi, bLo, bHi, positions)
            val size = best[2]
            if (size == 0) continue
            matched += size
            val start = best[0]
            val bStart = best[1]
            if (aLo < start && bLo < bStart) queue.addLast(listOf(aLo, start, bLo, bStart))
            if (start + size < aHi && bStart + size < bHi) {
                queue.addLast(listOf(start + size, aHi, bStart + size, bHi))
            }
        }
        return matched
    }

    /** Returns `[aStart, bStart, size]` of the longest matching run inside the two windows. */
    private fun longestMatch(
        a: String,
        b: String,
        aLo: Int,
        aHi: Int,
        bLo: Int,
        bHi: Int,
        positions: Map<Char, List<Int>>,
    ): IntArray {
        // Kept as a plain array rather than two int arrays: the b-junk positions of one i are looked up
        // at i - 1, and subtitle lines are short enough that the map version is the simpler correct one.
        var best = intArrayOf(aLo, bLo, 0)
        var previous = HashMap<Int, Int>()
        for (i in aLo until aHi) {
            val current = HashMap<Int, Int>()
            for (j in positions[a[i]] ?: emptyList()) {
                if (j < bLo) continue
                if (j >= bHi) break
                val run = (previous[j - 1] ?: 0) + 1
                current[j] = run
                if (run > best[2]) best = intArrayOf(i - run + 1, j - run + 1, run)
            }
            previous = current
        }
        return best
    }

    private fun tidy(text: String): String = text.trim().replace(WHITESPACE, " ")

    private val WHITESPACE = Regex("\\s+")
}
