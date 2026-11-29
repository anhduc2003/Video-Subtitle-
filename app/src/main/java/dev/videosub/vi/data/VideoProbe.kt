package dev.videosub.vi.data

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import dev.videosub.vi.pipeline.MediaProbe
import dev.videosub.vi.pipeline.ProbeFailure
import dev.videosub.vi.pipeline.ProbeResult
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads what the app needs to plan a run: duration, upright resolution, frame rate, size and
 * whether a hardware or software decoder can actually open the video track. A file that probes
 * fine but has no decodable video track fails here, before the person waits through an export.
 */
class ContentResolverVideoProbe(private val context: Context) : MediaProbe {

    override suspend fun probe(uri: String): ProbeResult = withContext(Dispatchers.IO) {
        val parsed = runCatching { Uri.parse(uri) }
            .getOrElse { return@withContext ProbeResult.Failure(ProbeFailure.UNREADABLE) }

        // A picker grant that died with a previous process, or a file that was moved, fails here
        // with a readable message instead of deep inside a decoder.
        val readable = runCatching {
            context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { descriptor ->
                descriptor.length != 0L || true
            } ?: false
        }.getOrDefault(false)
        if (!readable) return@withContext ProbeResult.Failure(ProbeFailure.UNREADABLE)

        val (displayName, sizeBytes) = queryOpenableColumns(parsed)

        val retriever = MediaMetadataRetriever()
        val metadata = try {
            retriever.setDataSource(context, parsed)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val codedWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val codedHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val frameRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toFloatOrNull()
                    ?.takeIf { duration > 0 }
                    ?.let { frames -> frames / (duration / 1000f) }
                ?: 30f
            val mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            Metadata(duration, codedWidth, codedHeight, rotation, frameRate, mimeType)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }

        if (metadata == null) return@withContext ProbeResult.Failure(ProbeFailure.UNREADABLE)
        if (metadata.durationMs <= 0L) return@withContext ProbeResult.Failure(ProbeFailure.EMPTY)
        if (metadata.codedWidth <= 0 || metadata.codedHeight <= 0) {
            return@withContext ProbeResult.Failure(ProbeFailure.NO_VIDEO_TRACK)
        }

        val videoMime = videoTrackMimeType(parsed)
            ?: return@withContext ProbeResult.Failure(ProbeFailure.NO_VIDEO_TRACK)
        if (!hasDecoder(videoMime)) {
            return@withContext ProbeResult.Failure(ProbeFailure.UNSUPPORTED_CODEC)
        }

        val quarterTurn = metadata.rotationDegrees % 180 != 0
        ProbeResult.Success(
            VideoInfo(
                uri = uri,
                displayName = displayName,
                durationMs = metadata.durationMs,
                width = if (quarterTurn) metadata.codedHeight else metadata.codedWidth,
                height = if (quarterTurn) metadata.codedWidth else metadata.codedHeight,
                frameRate = metadata.frameRate.takeIf { it.isFinite() && it > 0f } ?: 30f,
                sizeBytes = sizeBytes,
                mimeType = metadata.mimeType,
                rotationDegrees = metadata.rotationDegrees,
            ),
        )
    }

    private fun queryOpenableColumns(uri: Uri): Pair<String?, Long> {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
                    val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        cursor.getLong(sizeIndex)
                    } else {
                        0L
                    }
                    name to size
                } else {
                    null to 0L
                }
            } ?: (null to 0L)
        }.getOrDefault(null to 0L)
    }

    private fun videoTrackMimeType(uri: Uri): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME)
                mime?.takeIf { it.startsWith("video/") }
            }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun hasDecoder(mimeType: String): Boolean {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return codecs.codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
        }
    }

    private class Metadata(
        val durationMs: Long,
        val codedWidth: Int,
        val codedHeight: Int,
        val rotationDegrees: Int,
        val frameRate: Float,
        val mimeType: String?,
    )
}
