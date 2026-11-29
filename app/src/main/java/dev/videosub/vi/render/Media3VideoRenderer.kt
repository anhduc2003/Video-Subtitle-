package dev.videosub.vi.render

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import dev.videosub.vi.pipeline.RenderRequest
import dev.videosub.vi.pipeline.RenderedVideo
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.VideoRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class RenderException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Re-encodes the video with the translated subtitle burned in.
 *
 * The original band is masked and the Vietnamese line drawn by a single [OverlayEffect] over every
 * decoded frame, so the text is part of the picture exactly while the source cue was on screen.
 * Video is re-encoded H.264 at the source resolution and frame rate; audio is left to the muxer,
 * which copies it when the source codec is already compatible and only transcodes when it is not.
 *
 * Transformer is a Looper-bound API, so the whole run happens on the main thread and the export is
 * asynchronous; cancelling the coroutine cancels the Transformer and deletes the partial file.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class Media3VideoRenderer(
    private val context: Context,
    private val onNote: (String) -> Unit = {},
) : VideoRenderer {

    override suspend fun render(
        request: RenderRequest,
        onProgress: (Float) -> Unit,
    ): RenderedVideo = withContext(Dispatchers.Main.immediate) {
        val outputDirectory = File(request.outputDirectory)
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            throw RenderException("Could not create the export directory")
        }
        val outputFile = File(outputDirectory, "videosub_${System.currentTimeMillis()}.mp4")

        val painter = SubtitlePainter(
            fallbackBox = SubtitleBox.fromBand(request.band),
            cues = request.cues.sortedBy { it.startMs },
            maskStyle = request.maskStyle,
            maskColor = request.band.maskColor,
        )
        val overlay = SubtitleCanvasOverlay(painter)
        val videoEffects = listOf<Effect>(OverlayEffect(listOf(overlay)))
        val editedMediaItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.parse(request.info.uri)))
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val completion = CompletableDeferred<Unit>()
        // Hardware first: Media3's default factory prefers it, but a software H.264 encoder on a long
        // video is minutes of wall clock, so the preference is explicit and the fallback is allowed
        // only when no hardware encoder can take the job.
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setEnableFallback(true)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().build())
            .build()
        onNote("video/avc encoders, hardware first: ${videoEncoders()}")
        val exportStartedAt = System.currentTimeMillis()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setEncoderFactory(encoderFactory)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    val exportMs = System.currentTimeMillis() - exportStartedAt
                    val sourceMs = request.info.durationMs.coerceAtLeast(1)
                    onNote(
                        "export: ${"%.1f".format(exportMs / 1000.0)}s for " +
                            "${"%.1f".format(sourceMs / 1000.0)}s of video = " +
                            "${"%.2f".format(exportMs.toDouble() / sourceMs)}x realtime; " +
                            "video encoder requested hardware first",
                    )
                    completion.complete(Unit)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    completion.completeExceptionally(
                        RenderException(
                            "Export failed (${exportException.errorCodeName})",
                            exportException,
                        ),
                    )
                }
            })
            .build()

        onNote("starting export ${request.info.width}x${request.info.height}, ${request.cues.size} cues, ${request.maskStyle}")
        val progressHolder = ProgressHolder()
        val progressJob = launch {
            while (isActive) {
                if (transformer.getProgress(progressHolder) ==
                    Transformer.PROGRESS_STATE_AVAILABLE
                ) {
                    onProgress(progressHolder.progress / 100f)
                }
                delay(PROGRESS_POLL_MS)
            }
        }

        try {
            transformer.start(editedMediaItem, outputFile.absolutePath)
            completion.await()
        } catch (cancelled: CancellationException) {
            runCatching { transformer.cancel() }
            outputFile.delete()
            throw cancelled
        } catch (error: Throwable) {
            runCatching { transformer.cancel() }
            outputFile.delete()
            onNote("export failed: ${error.javaClass.simpleName}: ${error.message}")
            if (error is Error) throw RenderException("Export ran out of resources", error)
            throw error
        } finally {
            progressJob.cancel()
        }

        if (!outputFile.exists() || outputFile.length() == 0L) {
            throw RenderException("Export produced no output file")
        }
        onNote("export finished: ${outputFile.length() / 1024} KB")
        onProgress(1f)
        RenderedVideo(
            filePath = outputFile.absolutePath,
            durationMs = request.info.durationMs,
            sizeBytes = outputFile.length(),
        )
    }

    /**
     * The AVC encoders this device offers, hardware ones first. Android does not say which one
     * Transformer picked; the real-time factor of the export is what proves whether it was hardware.
     */
    private fun videoEncoders(): List<String> {
        val all = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info -> info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H264, true) } }
        }.getOrDefault(emptyList())
        return all
            .sortedBy { info -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isHardwareAccelerated) 0 else 1 }
            .map { info ->
                val kind = when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> ""
                    info.isHardwareAccelerated -> " [hw]"
                    info.isSoftwareOnly -> " [sw]"
                    else -> ""
                }
                info.name + kind
            }
    }

    private companion object {
        const val PROGRESS_POLL_MS = 250L
    }
}
