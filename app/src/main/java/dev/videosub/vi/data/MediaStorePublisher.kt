package dev.videosub.vi.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.videosub.vi.pipeline.MediaPublisher
import dev.videosub.vi.pipeline.PublishedVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Puts finished files where a person can find them outside the app: `Movies/VideoSubVi` for the
 * video, `Download/VideoSubVi` for an optional `.srt`.
 *
 * API 29+ goes through MediaStore with a relative path and an IS_PENDING window, so a half-copied
 * file never appears in the gallery. Older devices write to public storage and register the file.
 */
class MediaStorePublisher(private val context: Context) : MediaPublisher {

    override suspend fun publish(videoFile: String, displayName: String): PublishedVideo =
        withContext(Dispatchers.IO) {
            @Suppress("TooGenericExceptionCaught")
            try {
                publishOrThrow(videoFile, displayName)
            } catch (failure: Exception) {
                throw IllegalStateException(
                    "Saving the export failed: ${failure.javaClass.simpleName}: ${failure.message}",
                    failure,
                )
            }
        }

    private suspend fun publishOrThrow(videoFile: String, displayName: String): PublishedVideo =
        withContext(Dispatchers.IO) {
            val source = File(videoFile)
            if (!source.exists()) throw IllegalStateException("Exported file is missing")
            val target = uniqueName(displayName, ".mp4")
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                publishScoped(source, target, "video/mp4", MOVIES_RELATIVE_PATH, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
            } else {
                publishLegacy(source, target, "video/mp4", Environment.DIRECTORY_MOVIES)
            }
            val size = source.length()
            runCatching { source.delete() }
            PublishedVideo(uri = uri, displayName = target, sizeBytes = size)
        }

    suspend fun saveSrt(content: String, displayName: String): String = withContext(Dispatchers.IO) {
        val target = uniqueName(displayName, ".srt")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, target)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-subrip")
                put(MediaStore.Downloads.RELATIVE_PATH, DOWNLOADS_RELATIVE_PATH)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = context.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create the subtitle file")
            try {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(content.toByteArray())
                } ?: throw IllegalStateException("Could not write the subtitle file")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw e
            }
            uri.toString()
        } else {
            val directory = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                FOLDER_NAME,
            )
            directory.mkdirs()
            val file = File(directory, target)
            file.writeText(content)
            registerLegacy(file, "application/x-subrip")
        }
    }

    private fun publishScoped(
        source: File,
        displayName: String,
        mimeType: String,
        relativePath: String,
        collection: Uri,
    ): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("The gallery refused a new file")
        try {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("Could not open the destination file")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            throw e
        }
        return uri.toString()
    }

    private fun publishLegacy(
        source: File,
        displayName: String,
        mimeType: String,
        publicDirectory: String,
    ): String {
        val directory = File(
            Environment.getExternalStoragePublicDirectory(publicDirectory),
            FOLDER_NAME,
        )
        directory.mkdirs()
        val target = File(directory, displayName)
        source.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        return registerLegacy(target, mimeType)
    }

    private fun registerLegacy(file: File, mimeType: String): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            @Suppress("DEPRECATION")
            put(MediaStore.MediaColumns.DATA, file.absolutePath)
        }
        @Suppress("DEPRECATION")
        val collection = if (mimeType.startsWith("video/")) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        return context.contentResolver.insert(collection, values)?.toString() ?: file.absolutePath
    }

    private fun uniqueName(displayName: String, extension: String): String {
        val base = displayName.substringBeforeLast('.').ifBlank { "video" }
        val stamp = System.currentTimeMillis().toString().takeLast(6)
        return "${base}_${stamp}$extension"
    }

    private companion object {
        const val FOLDER_NAME = "VideoSubVi"
        val DOWNLOADS_RELATIVE_PATH = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER_NAME/"
        val MOVIES_RELATIVE_PATH = "${Environment.DIRECTORY_MOVIES}/$FOLDER_NAME/"
    }
}
