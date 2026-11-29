package dev.videosub.vi.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A rolling, local-only trace of what the pipeline was doing.
 *
 * Crashes get their own file; this is the breadcrumb trail written *before* heavy work starts, so a
 * report can say which sub-step the process died in — opening the retriever, decoding the first
 * frame, starting the export — rather than only that a stage began.
 */
class SessionLog(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "logs").apply { mkdirs() }.resolve("session.log")

    @Synchronized
    fun note(tag: String, message: String) {
        runCatching {
            val line = "${stamp()} [$tag] ${message.take(300)}\n"
            val current = file
            if (current.length() > MAX_BYTES) current.writeText("")
            current.appendText(line)
        }
    }

    @Synchronized
    fun tail(maxChars: Int = MAX_TAIL_CHARS): String = runCatching {
        val text = file.readText()
        if (text.length <= maxChars) text else text.takeLast(maxChars)
    }.getOrDefault("")

    private fun stamp(): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())

    private companion object {
        const val MAX_BYTES = 256L * 1024
        const val MAX_TAIL_CHARS = 8192
    }
}
