package dev.videosub.vi.pipeline

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The stage machine without Android: verifies the order of the stages, the single monotonic
 * percentage, that the detector's tracks reach the cues as per-frame boxes, and that an empty read
 * becomes a first-class "no subtitles" failure rather than an empty export.
 */
class TranslationPipelineTest {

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
    private val fallbackBand = SubtitleBand(0.05f, 0.70f, 0.95f, 0.80f)
    private val topBox = SubtitleBox(0.05f, 0.70f, 0.95f, 0.78f)
    private val lowerBox = SubtitleBox(0.05f, 0.82f, 0.95f, 0.90f)

    private class RecordingRenderer : VideoRenderer {
        var request: RenderRequest? = null
        override suspend fun render(request: RenderRequest, onProgress: (Float) -> Unit): RenderedVideo {
            this.request = request
            onProgress(0.5f)
            onProgress(1f)
            return RenderedVideo("/tmp/out.mp4", request.info.durationMs, 1234)
        }
    }

    private class FakePublisher : MediaPublisher {
        override suspend fun publish(videoFile: String, displayName: String): PublishedVideo =
            PublishedVideo("content://saved/1", displayName, 1234)
    }

    @Test
    fun `runs every stage in order and reports one monotonic percentage`() = runTest {
        val renderer = RecordingRenderer()
        val pipeline = TranslationPipeline(
            probe = object : MediaProbe {
                override suspend fun probe(uri: String) = ProbeResult.Success(info)
            },
            detector = object : SubtitleDetector {
                override suspend fun detect(
                    info: VideoInfo,
                    onProgress: (Float) -> Unit,
                    preview: Boolean,
                ): SubtitleTimeline {
                    onProgress(0.5f)
                    onProgress(1f)
                    return SubtitleTimeline(
                        tracks = listOf(
                            SubtitleTrack(
                                startMs = 900,
                                endMs = 2_500,
                                boxes = listOf(CueBox(1_000, topBox), CueBox(1_500, lowerBox)),
                            ),
                        ),
                        fallbackBand = fallbackBand,
                        confidence = 0.4f,
                    )
                }

                override fun boxFinder() = TextBoxFinder { _, _, _ -> topBox }
            },
            ocr = object : SubtitleOcr {
                override val supportedScripts = listOf(OcrScript.LATIN)
                override suspend fun readCues(
                    info: VideoInfo,
                    timeline: SubtitleTimeline,
                    boxFinder: TextBoxFinder,
                    script: OcrScript,
                    onProgress: (Float) -> Unit,
                ): OcrResult {
                    onProgress(1f)
                    return OcrResult(
                        cues = listOf(Cue(1_000, 2_400, "hello there")),
                        sampledFrames = 10,
                        framesWithText = 8,
                        script = OcrScript.LATIN,
                    )
                }
            },
            renderer = renderer,
            publisher = FakePublisher(),
            workDirectory = { File(System.getProperty("java.io.tmpdir")) },
        )

        val provider = object : TranslationProvider {
            override val id = "fake"
            override val displayName = "Fake"
            override suspend fun isAvailable() = true
            override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) = onProgress(1f)
            override suspend fun translate(lines: List<String>, targetLanguage: String) =
                lines.map { "vi:$it" }
        }

        val percents = mutableListOf<Int>()
        val result = pipeline.process(
            ProcessRequest(info, fallbackBand, provider, MaskStyle.SOLID, script = OcrScript.LATIN),
        ) { progress -> percents += progress.percent }

        assertEquals(percents.sorted(), percents)
        assertEquals(100, percents.last())
        assertEquals("vi:hello there", result.cues.single().translatedText)
        // The cue left the OCR stage without boxes and picked up the detector's observations.
        assertEquals(listOf(topBox, lowerBox), result.cues.single().boxes.map { it.box })
        assertNotNull(renderer.request)
        assertEquals(MaskStyle.SOLID, renderer.request!!.maskStyle)
        assertEquals("content://saved/1", result.published.uri)
    }

    @Test
    fun `an Error from a stage becomes a reported failure instead of killing the caller`() = runTest {
        val pipeline = TranslationPipeline(
            probe = object : MediaProbe {
                override suspend fun probe(uri: String) = ProbeResult.Success(info)
            },
            detector = object : SubtitleDetector {
                override suspend fun detect(
                    info: VideoInfo,
                    onProgress: (Float) -> Unit,
                    preview: Boolean,
                ) = SubtitleTimeline(fallbackBand = fallbackBand)

                override fun boxFinder() = TextBoxFinder { _, _, _ -> topBox }
            },
            ocr = object : SubtitleOcr {
                override val supportedScripts = listOf(OcrScript.LATIN)
                override suspend fun readCues(
                    info: VideoInfo,
                    timeline: SubtitleTimeline,
                    boxFinder: TextBoxFinder,
                    script: OcrScript,
                    onProgress: (Float) -> Unit,
                ) = OcrResult(listOf(Cue(1_000, 2_000, "hello")), 10, 8)
            },
            renderer = object : VideoRenderer {
                override suspend fun render(request: RenderRequest, onProgress: (Float) -> Unit): RenderedVideo =
                    throw OutOfMemoryError("bitmap too large")
            },
            publisher = FakePublisher(),
            workDirectory = { File(System.getProperty("java.io.tmpdir")) },
        )
        val provider = object : TranslationProvider {
            override val id = "fake"
            override val displayName = "Fake"
            override suspend fun isAvailable() = true
            override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) = Unit
            override suspend fun translate(lines: List<String>, targetLanguage: String) = lines
        }

        val error = runCatching {
            pipeline.process(ProcessRequest(info, fallbackBand, provider, MaskStyle.SOLID)) {}
        }.exceptionOrNull()

        // The caller catches Exception, so an Error must arrive as one.
        assertTrue("got ${error?.javaClass?.name}: ${error?.message}", error is PipelineException)
        assertEquals(PipelineStage.RENDERING, (error as PipelineException).stage)
    }

    @Test
    fun `a read with no text is a failure, not an empty export`() = runTest {
        val pipeline = TranslationPipeline(
            probe = object : MediaProbe {
                override suspend fun probe(uri: String) = ProbeResult.Success(info)
            },
            detector = object : SubtitleDetector {
                override suspend fun detect(
                    info: VideoInfo,
                    onProgress: (Float) -> Unit,
                    preview: Boolean,
                ) = SubtitleTimeline(fallbackBand = fallbackBand)

                override fun boxFinder() = TextBoxFinder { _, _, _ -> null }
            },
            ocr = object : SubtitleOcr {
                override val supportedScripts = listOf(OcrScript.LATIN)
                override suspend fun readCues(
                    info: VideoInfo,
                    timeline: SubtitleTimeline,
                    boxFinder: TextBoxFinder,
                    script: OcrScript,
                    onProgress: (Float) -> Unit,
                ) = OcrResult(emptyList(), sampledFrames = 120, framesWithText = 0)
            },
            renderer = RecordingRenderer(),
            publisher = FakePublisher(),
            workDirectory = { File(System.getProperty("java.io.tmpdir")) },
        )
        val provider = object : TranslationProvider {
            override val id = "fake"
            override val displayName = "Fake"
            override suspend fun isAvailable() = true
            override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) = Unit
            override suspend fun translate(lines: List<String>, targetLanguage: String) = lines
        }

        val error = runCatching {
            pipeline.process(ProcessRequest(info, fallbackBand, provider, MaskStyle.SOLID)) {}
        }.exceptionOrNull()

        assertTrue(error is NoSubtitlesFoundException)
        assertEquals(120, (error as NoSubtitlesFoundException).sampledFrames)
    }

    @Test
    fun `the line counter reaches the telemetry seam and the progress detail`() = runTest {
        val pipeline = TranslationPipeline(
            probe = object : MediaProbe {
                override suspend fun probe(uri: String) = ProbeResult.Success(info)
            },
            detector = object : SubtitleDetector {
                override suspend fun detect(
                    info: VideoInfo,
                    onProgress: (Float) -> Unit,
                    preview: Boolean,
                ) = SubtitleTimeline(
                    tracks = listOf(
                        SubtitleTrack(900, 2_100, listOf(CueBox(1_000, topBox))),
                        SubtitleTrack(2_400, 3_600, listOf(CueBox(2_500, topBox))),
                    ),
                    fallbackBand = fallbackBand,
                    cueTracks = true,
                )

                override fun boxFinder() = TextBoxFinder { _, _, _ -> topBox }
            },
            ocr = object : SubtitleOcr {
                override val supportedScripts = listOf(OcrScript.LATIN)
                override suspend fun readCues(
                    info: VideoInfo,
                    timeline: SubtitleTimeline,
                    boxFinder: TextBoxFinder,
                    script: OcrScript,
                    onProgress: (Float) -> Unit,
                ) = OcrResult(
                    cues = listOf(Cue(1_000, 2_000, "你好"), Cue(2_500, 3_500, "再见")),
                    sampledFrames = 10,
                    framesWithText = 9,
                    script = OcrScript.LATIN,
                )
            },
            renderer = RecordingRenderer(),
            publisher = FakePublisher(),
            workDirectory = { File(System.getProperty("java.io.tmpdir")) },
        )
        val provider = object : TranslationProvider {
            override val id = "fake"
            override val displayName = "Fake"
            override suspend fun isAvailable() = true
            override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) = onProgress(1f)
            override suspend fun translate(lines: List<String>, targetLanguage: String) =
                lines.map { "vi:$it" }
        }
        val counted = mutableListOf<Pair<Int, Int>>()
        val details = mutableListOf<String?>()

        pipeline.process(
            ProcessRequest(
                info = info,
                band = fallbackBand,
                provider = provider,
                maskStyle = MaskStyle.SOLID,
                script = OcrScript.LATIN,
                cueProgress = { read, total -> counted += read to total },
            ),
        ) { progress -> if (progress.stage == PipelineStage.TRANSLATING) details += progress.detail }

        // A cue-track timeline knows the total before OCR starts, so the counter moves while reading.
        assertEquals(0 to 2, counted.first())
        assertEquals(2 to 2, counted.last())
        assertTrue("counter went backwards: $counted", counted.zipWithNext().all { (a, b) -> a.first <= b.first })
        // Translation no longer rewrites the counter; the telemetry above owns it.
        assertTrue("translation wrote a counter detail: $details", details.all { it == null })
    @Test
    fun `every stage reports its own wall clock`() = runTest {
        val reported = mutableListOf<List<StageTiming>>()
        val pipeline = TranslationPipeline(
            probe = object : MediaProbe {
                override suspend fun probe(uri: String) = ProbeResult.Success(info)
            },
            detector = object : SubtitleDetector {
                override suspend fun detect(
                    info: VideoInfo,
                    onProgress: (Float) -> Unit,
                    preview: Boolean,
                ) = SubtitleTimeline(
                    tracks = listOf(SubtitleTrack(900, 2_500, listOf(CueBox(1_000, topBox)))),
                    fallbackBand = fallbackBand,
                    cueTracks = true,
                    analyzedFrames = 2_670,
                )

                override fun boxFinder() = TextBoxFinder { _, _, _ -> topBox }
            },
            ocr = object : SubtitleOcr {
                override val supportedScripts = listOf(OcrScript.LATIN)
                override suspend fun readCues(
                    info: VideoInfo,
                    timeline: SubtitleTimeline,
                    boxFinder: TextBoxFinder,
                    script: OcrScript,
                    onProgress: (Float) -> Unit,
                ) = OcrResult(
                    cues = listOf(Cue(1_000, 2_400, "hello")),
                    sampledFrames = 523,
                    framesWithText = 523,
                    script = OcrScript.LATIN,
                )
            },
            renderer = object : VideoRenderer {
                override suspend fun render(request: RenderRequest, onProgress: (Float) -> Unit) =
                    RenderedVideo("/tmp/out.mp4", request.info.durationMs, 1)
            },
            publisher = FakePublisher(),
            workDirectory = { File(System.getProperty("java.io.tmpdir")) },
            onTimings = { reported += it },
        )

        val result = pipeline.process(ProcessRequest(info, fallbackBand, silentProvider(), MaskStyle.SOLID)) {}

        assertEquals(listOf("probe", "detect", "ocr", "translate", "render"), reported.single().map { it.label })
        assertEquals(2_670, reported.single().first { it.label == "detect" }.frames)
        assertEquals(523, reported.single().first { it.label == "ocr" }.frames)
        assertEquals(reported.single().map { it.label }, result.timings.map { it.label })
        assertTrue("a stage reported a negative clock: ${result.timings}", result.timings.all { it.elapsedMs >= 0 })
    }
}

    @Test
    fun `a stage that reports every sampled frame is throttled before it reaches the screen`() = runTest {
        val frames = 2_000
        val pipeline = TranslationPipeline(
            probe = object : MediaProbe {
                override suspend fun probe(uri: String) = ProbeResult.Success(info)
            },
            detector = object : SubtitleDetector {
                override suspend fun detect(
                    info: VideoInfo,
                    onProgress: (Float) -> Unit,
                    preview: Boolean,
                ): SubtitleTimeline {
                    repeat(frames) { index -> onProgress(index.toFloat() / frames) }
                    return SubtitleTimeline(
                        tracks = listOf(SubtitleTrack(900, 2_500, listOf(CueBox(1_000, topBox)))),
                        fallbackBand = fallbackBand,
                    )
                }

                override fun boxFinder() = TextBoxFinder { _, _, _ -> topBox }
            },
            ocr = object : SubtitleOcr {
                override val supportedScripts = listOf(OcrScript.LATIN)
                override suspend fun readCues(
                    info: VideoInfo,
                    timeline: SubtitleTimeline,
                    boxFinder: TextBoxFinder,
                    script: OcrScript,
                    onProgress: (Float) -> Unit,
                ): OcrResult {
                    repeat(frames) { index -> onProgress(index.toFloat() / frames) }
                    return OcrResult(
                        cues = listOf(Cue(1_000, 2_400, "hello")),
                        sampledFrames = frames,
                        framesWithText = frames / 2,
                        script = OcrScript.LATIN,
                    )
                }
            },
            renderer = object : VideoRenderer {
                override suspend fun render(request: RenderRequest, onProgress: (Float) -> Unit): RenderedVideo {
                    repeat(frames) { index -> onProgress(index.toFloat() / frames) }
                    return RenderedVideo("/tmp/out.mp4", request.info.durationMs, 1)
                }
            },
            publisher = FakePublisher(),
            workDirectory = { File(System.getProperty("java.io.tmpdir")) },
        )

        val percents = mutableListOf<Int>()
        pipeline.process(
            ProcessRequest(info, fallbackBand, silentProvider(), MaskStyle.SOLID),
        ) { progress -> percents += progress.percent }

        // 6000 stage callbacks become a handful of screen updates; every stage still lands on its own
        // final percentage, and the bar never goes backwards.
        assertTrue("too many updates: ${percents.size} — $percents", percents.size <= 12)
        assertEquals(percents.sorted(), percents)
        assertEquals(100, percents.last())
        assertTrue("analyzing never finished: $percents", percents.contains(StageWeight.startPercent(PipelineStage.READING_SUBTITLES)))
        assertTrue("reading never finished: $percents", percents.contains(StageWeight.startPercent(PipelineStage.TRANSLATING)))
        assertTrue("translating never finished: $percents", percents.contains(StageWeight.startPercent(PipelineStage.RENDERING)))
    }

    private fun silentProvider(): TranslationProvider = object : TranslationProvider {
        override val id = "fake"
        override val displayName = "Fake"
        override suspend fun isAvailable() = true
        override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) = onProgress(1f)
        override suspend fun translate(lines: List<String>, targetLanguage: String) = lines
    }
}
