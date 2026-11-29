package dev.videosub.vi.detect

import dev.videosub.vi.pipeline.SubtitleDetector
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.TextBoxFinder
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.CancellationException

/**
 * Runs the stage library first and keeps the built-in row scan as the safety net.
 *
 * Three ways the library can let the app down all end in the same place: a build without it (the
 * caller then wires the row scan directly), a library that throws on a frame it cannot handle, and
 * a library that finishes without finding a caption track. The person still gets a video, a worse
 * one, instead of a failed run.
 *
 * A single monotonic cursor covers both attempts: the library's own progress is passed through, and a
 * fallback that starts from zero can never pull the bar backwards.
 */
class FallbackSubtitleDetector(
    private val primary: SubtitleDetector,
    private val fallback: SubtitleDetector,
    private val onNote: (String) -> Unit = {},
) : SubtitleDetector {

    @Volatile
    private var primaryRan = false

    override suspend fun detect(
        info: VideoInfo,
        onProgress: (Float) -> Unit,
        preview: Boolean,
    ): SubtitleTimeline {
        var reported = 0f
        val monotonic: (Float) -> Unit = { fraction ->
            val next = maxOf(reported, fraction.coerceIn(0f, 1f))
            if (next > reported) {
                reported = next
                onProgress(next)
            }
        }

        val detected = try {
            primary.detect(info, monotonic, preview)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            if (failure is Error) System.gc()
            onNote("library detector failed: ${failure.javaClass.simpleName}: ${failure.message}")
            SubtitleTimeline()
        }

        if (detected.tracks.isNotEmpty()) {
            primaryRan = true
            return detected
        }

        primaryRan = false
        onNote("library detector found no caption track; using the built-in row scan")
        return fallback.detect(info, monotonic, preview)
    }

    /**
     * When the library ran, its own timeline is the per-frame truth and the OCR stage reads boxes
     * from there; the row scan's finder would only add a second, coarser guess.
     */
    override fun boxFinder(): TextBoxFinder = TextBoxFinder { pixels, width, height ->
        if (primaryRan) null else fallback.boxFinder().findBox(pixels, width, height)
    }
}
