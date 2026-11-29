package dev.videosub.vi.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.content.ContentValues
import android.net.Uri
import androidx.core.content.FileProvider
import dev.videosub.vi.pipeline.PipelineStage
import dev.videosub.vi.pipeline.VideoInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class CrashReport(
    val file: File,
    val timestamp: Long,
    val kind: String,
    val summary: String,
) {
    fun text(maxChars: Int = 64 * 1024): String {
        val raw = runCatching { file.readText() }.getOrDefault("")
        return if (raw.length <= maxChars) raw else raw.take(maxChars) + "\n… truncated"
    }
}

/**
 * Local-only crash and failure recorder.
 *
 * The person cannot send a logcat, so every uncaught exception and every failed pipeline stage is
 * written to a timestamped file the app can show on the next launch and share as an ordinary file.
 * No SDK, no upload, no analytics: the report contains device/app/build facts and the stack trace,
 * and nothing about the person's content except the input's size, duration and codec.
 */
class CrashRecorder(private val context: Context) {

    private val logsDirectory: File
        get() = File(context.filesDir, "logs").apply { mkdirs() }

    /**
     * Routes uncaught exceptions on any thread through the recorder, then lets the previous handler
     * do its job so the crash still behaves like a crash.
     */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(throwable, kind = "uncaught", threadName = thread.name) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun recordPipelineFailure(stage: PipelineStage, throwable: Throwable, info: VideoInfo?) {
        runCatching { record(throwable, kind = "pipeline-${stage.name.lowercase()}", stage = stage, info = info) }
    }

    fun record(
        throwable: Throwable,
        kind: String,
        stage: PipelineStage? = null,
        info: VideoInfo? = null,
        threadName: String? = null,
    ): CrashReport {
        val now = System.currentTimeMillis()
        val body = buildString {
            appendLine("VideoSubVi diagnostics")
            appendLine("time: ${isoTime(now)}")
            appendLine("kind: $kind")
            appendLine("app: ${versionName()} (${versionCode()}) ${context.packageName}")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("memory: ${memoryFacts()}")
            appendLine("stage: ${stage?.name ?: "-"}")
            appendLine("thread: ${threadName ?: Thread.currentThread().name}")
            appendLine("input: ${describe(info)}")
            appendLine()
            appendLine("${throwable.javaClass.name}: ${throwable.message}")
            appendLine(throwable.stackTraceToString())
        }
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        val file = File(logsDirectory, "crash-$timestamp-${kind.take(24)}.txt")
        file.writeText(body)
        mirrorToDocuments(file.name, body)
        trimOldLogs()
        return CrashReport(
            file = file,
            timestamp = now,
            kind = kind,
            summary = "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty().take(160)}",
        )
    }

    fun recent(limit: Int = 5): List<CrashReport> = (logsDirectory.listFiles() ?: emptyArray())
        .filter { it.isFile && it.name.startsWith("crash-") }
        .sortedByDescending { it.lastModified() }
        .take(limit)
        .mapNotNull { file ->
            val kind = file.name.removePrefix("crash-").substringAfter('-', "unknown").substringBefore('-')
            val summaryLine = runCatching {
                file.useLines { lines ->
                    lines.firstOrNull { it.startsWith("java.") || it.startsWith("kotlin.") }
                        ?: lines.firstOrNull { it.startsWith("java.lang.") }
                }
            }.getOrNull().orEmpty()
            CrashReport(file, file.lastModified(), kind, summaryLine.take(160))
        }

    fun latest(): CrashReport? = recent(1).firstOrNull()

    fun acknowledge(report: CrashReport) {
        runCatching { report.file.delete() }
    }

    /** Opens the share sheet for one report. The caller decides where the button lives. */
    fun shareIntent(report: CrashReport): Intent {
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.files", report.file)
        }.getOrNull()
        val intent = if (uri != null) {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("log", uri)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, report.text())
            }
        }
        return Intent.createChooser(intent, null)
    }

    private fun mirrorToDocuments(name: String, body: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOCUMENTS}/VideoSubVi/logs/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = context.contentResolver.insert(collection, values) ?: return
                context.contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray()) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } else {
                val directory = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                    "VideoSubVi/logs",
                )
                directory.mkdirs()
                File(directory, name).writeText(body)
            }
        }
    }

    private fun trimOldLogs() {
        runCatching {
            (logsDirectory.listFiles() ?: emptyArray())
                .filter { it.name.startsWith("crash-") }
                .sortedByDescending { it.lastModified() }
                .drop(MAX_LOGS)
                .forEach { it.delete() }
        }
    }

    private fun describe(info: VideoInfo?): String {
        if (info == null) return "-"
        return "${info.width}x${info.height}, " +
            "${"%.1f".format(Locale.US, info.frameRate)} fps, " +
            "${info.durationMs / 1000}s, " +
            "${info.sizeBytes / (1024 * 1024)} MB, " +
            "${info.mimeType ?: "unknown codec"}, rotation ${info.rotationDegrees}"
    }

    private fun memoryFacts(): String {
        val runtime = Runtime.getRuntime()
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val lowRam = activityManager?.isLowRamDevice == true
        val memoryClass = activityManager?.memoryClass ?: -1
        return "max=${runtime.maxMemory() / (1024 * 1024)} MB, " +
            "class=$memoryClass MB, lowRam=$lowRam"
    }

    private fun versionName(): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName ?: "?"
    }.getOrDefault("?")

    private fun versionCode(): Long = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(0L)

    private fun isoTime(millis: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(millis))
    }

    private companion object {
        const val MAX_LOGS = 20
    }
}
