package dev.videosub.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CueMergeTest {

    private fun cue(startMs: Long, endMs: Long, text: String) = OcrCue(startMs, endMs, text)

    @Test
    fun `similarity matches difflib on realistic caption pairs`() {
        // Reference values from Python's difflib.SequenceMatcher(None, a, b).ratio().
        fun ratio(a: String, b: String) = CueMerge.similarity(a, b)
        assertEquals(0.923077f, ratio("你到底想怎样", "你到底想怎样?"), 1e-5f)
        assertEquals(0.909091f, ratio("这小子有种", "这小子有点种"), 1e-5f)
        assertEquals(0.857143f, ratio("别走, 听我说完", "别走听我说完"), 1e-5f)
        assertEquals(1f, ratio("一", "一"))
        assertEquals(0.5f, ratio("你好", "你们"), 1e-5f)
        assertEquals(0.8f, ratio("我们走着瞧", "我们走着看"), 1e-5f)
        assertEquals(1f, ratio("", ""))
        assertEquals(0.666667f, ratio("啊", "啊?"), 1e-5f)
        assertEquals(0.5f, ratio("师父", "师傅"), 1e-5f)
    }

    @Test
    fun `similarity handles repeated characters the way difflib does`() {
        // Reference from difflib, where a repeated character is the case the block matcher treats
        // differently from an edit distance.
        assertEquals(0.857143f, CueMerge.similarity("好好想想", "好想想"), 1e-5f)
        assertEquals(0.75f, CueMerge.similarity("哈哈哈", "哈哈哈哈哈"), 1e-5f)
    }

    @Test
    fun `sameText compares position by position`() {
        assertTrue(CueMerge.sameText(listOf("a", "b"), listOf("a", "b")))
        assertTrue(!CueMerge.sameText(listOf("a", "b"), listOf("b", "a")))
        assertTrue(!CueMerge.sameText(listOf("a"), listOf("a", "b")))
        assertTrue(CueMerge.sameText(emptyList(), emptyList()))
    }

    @Test
    fun `a caption split by one bad frame becomes one cue`() {
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "你到底想怎样"),
                cue(1_600, 2_200, "你到底想怎样?"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(1_000, merged[0].startMs)
        assertEquals(2_200, merged[0].endMs)
        assertEquals("你到底想怎样?", merged[0].text)
    }

    @Test
    fun `a gap over half a second keeps the cues apart`() {
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "你到底想怎样"),
                cue(2_100, 2_600, "你到底想怎样"),
            ),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `a gap of exactly half a second is still merged`() {
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "你到底想怎样"),
                cue(2_000, 2_600, "你到底想怎样"),
            ),
        )
        assertEquals(1, merged.size)
    }

    @Test
    fun `different captions close together stay apart`() {
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "别走, 听我说完"),
                cue(1_550, 2_100, "我们走着瞧"),
            ),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `a three-character line is never fuzzy matched`() {
        // Under the four-character floor only an exact match merges, because two short lines can be
        // one character apart and mean different things.
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "干什么"),
                cue(1_550, 2_100, "干什么啊"),
            ),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `a short reading inside a longer sentence is folded in`() {
        // Containment is the fallback branch, not an addition: once both sides are longer than three
        // characters only the similarity rule applies. A two-character reading inside a longer line
        // is the case it exists for — the recogniser lost the rest of the line.
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "你到底想怎样"),
                cue(1_550, 2_000, "怎样"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals("你到底想怎样", merged[0].text)
    }

    @Test
    fun `two long lines are compared by similarity, not by containment`() {
        // The source rule is an if/elif chain: a five-character line contained in a seven-character
        // one at 0.833 similarity stays two cues. Worth pinning, because the intuitive behaviour
        // (containment always wins) is not what 0.85 was calibrated for.
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "你跟我过来一下"),
                cue(1_550, 2_000, "你跟我过来"),
            ),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `the longer spelling wins on a merge`() {
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_500, "你到底想怎"),
                cue(1_550, 2_000, "你到底想怎样"),
            ),
        )
        assertEquals("你到底想怎样", merged[0].text)
    }

    @Test
    fun `blank entries disappear`() {
        val merged = CueMerge.merge(
            listOf(
                cue(1_000, 1_400, "  "),
                cue(1_500, 2_000, "啊"),
                cue(2_100, 2_400, ""),
                cue(2_500, 3_000, "啊"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals("啊", merged[0].text)
        assertEquals(1_500, merged[0].startMs)
        assertEquals(3_000, merged[0].endMs)
    }

    @Test
    fun `duplicate cues on a long gap collapse into one run`() {
        val merged = CueMerge.merge(
            listOf(
                cue(0, 900, "我靠"),
                cue(950, 2_000, "我靠"),
                cue(2_050, 3_100, "我靠"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(0, merged[0].startMs)
        assertEquals(3_100, merged[0].endMs)
    }

    @Test
    fun `merging is order preserving and never invents a cue`() {
        val cues = listOf(
            cue(0, 500, "一"),
            cue(600, 1_200, "二"),
            cue(1_300, 1_900, "三"),
        )
        val merged = CueMerge.merge(cues)
        assertEquals(listOf("一", "二", "三"), merged.map { it.text })
    }

    @Test
    fun `an empty input stays empty`() {
        assertTrue(CueMerge.merge(emptyList()).isEmpty())
    }
}
