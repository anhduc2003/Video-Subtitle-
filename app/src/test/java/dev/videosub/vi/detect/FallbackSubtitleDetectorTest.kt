package dev.videosub.vi.detect

import dev.videosub.vi.pipeline.CueBox
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.SubtitleDetector
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.SubtitleTrack
import dev.videosub.vi.pipeline.TextBoxFinder
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The safety net around the stage library: however the library fails, the person still gets a
 * detector result, and the OCR stage keeps reading boxes from the detector that actually ran.
 */
class FallbackSubtitleDetectorTest {

    private val info = VideoInfo(
        uri = "content://video/1",
        displayName = "clip.mp4",
        durationMs = 60_000,
        width = 1080,
        height = 1920,
        frameRate = 30f,
        sizeBytes = 10_000_000,
        mimeType = "video/mp4",
    )
    private val box = SubtitleBox(0.05f, 0.70f, 0.95f, 0.80f)
    private val band = SubtitleBand(0.05f, 0.69f, 0.95f, 0.82f)

    private fun track(timeMs: Long = 1_000) = SubtitleTrack(
        startMs = timeMs - 200,
        endMs = timeMs + 800,
        boxes = listOf(CueBox(timeMs, box)),
    )

    private class FakeDetector(
        private val result: SubtitleTimeline?,
        private val failure: Throwable? = null,
        private val finderBox: SubtitleBox? = null,
    ) : SubtitleDetector {
        var calls = 0

        override suspend fun detect(
            info: VideoInfo,
            onProgress: (Float) -> Unit,
            preview: Boolean,
        ): SubtitleTimeline {
            calls++
            failure?.let { throw it }
            onProgress(1f)
            return result ?: SubtitleTimeline()
        }

        override fun boxFinder(): TextBoxFinder = TextBoxFinder { _, _, _ -> finderBox }
    }

    @Test
    fun `a library that throws hands the run to the row scan`() = runTest {
        val primary = FakeDetector(result = null, failure = IllegalStateException("decoder died"))
        val fallback = FakeDetector(
            result = SubtitleTimeline(tracks = listOf(track()), fallbackBand = band),
            finderBox = box,
        )
        val detector = FallbackSubtitleDetector(primary, fallback)

        val timeline = detector.detect(info)

        assertEquals(1, fallback.calls)
        assertEquals(1, timeline.tracks.size)
        // The row scan's finder must still be the one OCR crops with: the library never produced a timeline.
        assertEquals(box, detector.boxFinder().findBox(IntArray(4), 2, 2))
    }

    @Test
    fun `a library that finds nothing hands the run to the row scan`() = runTest {
        val primary = FakeDetector(result = SubtitleTimeline(confidence = 0f))
        val fallback = FakeDetector(result = SubtitleTimeline(tracks = listOf(track()), fallbackBand = band))

        val timeline = FallbackSubtitleDetector(primary, fallback).detect(info)

        assertEquals(1, fallback.calls)
        assertEquals(1, timeline.tracks.size)
    }

    @Test
    fun `a library with tracks keeps them, and OCR reads its timeline instead of a second guess`() = runTest {
        val primary = FakeDetector(result = SubtitleTimeline(tracks = listOf(track()), fallbackBand = band, confidence = 0.8f))
        val fallback = FakeDetector(result = SubtitleTimeline(tracks = listOf(track()), fallbackBand = band), finderBox = box)

        val detector = FallbackSubtitleDetector(primary, fallback)
        val timeline = detector.detect(info)

        assertEquals(0, fallback.calls)
        assertEquals(0.8f, timeline.confidence)
        assertNull(detector.boxFinder().findBox(IntArray(4), 2, 2))
    }

    @Test
    fun `progress covers the whole stage whichever detector ran`() = runTest {
        val primary = FakeDetector(result = SubtitleTimeline(tracks = listOf(track()), fallbackBand = band))
        val fractions = mutableListOf<Float>()
        FallbackSubtitleDetector(primary, FakeDetector(result = SubtitleTimeline()))
            .detect(info, { fractions += it })

        assertTrue("progress went backwards: $fractions", fractions.zipWithNext().all { (a, b) -> a <= b })
        assertEquals(1f, fractions.last())
    }

    @Test
    fun `the fallback alone still reports its own progress`() = runTest {
        val primary = FakeDetector(result = null, failure = IllegalStateException("boom"))
        val fallback = FakeDetector(result = SubtitleTimeline(tracks = listOf(track()), fallbackBand = band))
        val fractions = mutableListOf<Float>()

        FallbackSubtitleDetector(primary, fallback).detect(info, { fractions += it })

        assertTrue("progress went backwards: $fractions", fractions.zipWithNext().all { (a, b) -> a <= b })
        assertEquals(1f, fractions.last())
    }
}
