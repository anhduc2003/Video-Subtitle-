package dev.videosub.vi.data

import android.content.Context
import dev.videosub.vi.pipeline.PipelineStage
import java.io.File

data class StaleJob(
    val uri: String,
    val stage: String,
    val startedAt: Long,
)

/**
 * A one-line record of the run in flight.
 *
 * The app can be killed mid-export by the system, by the person swiping it away, or by a crash. The
 * journal is written before the first frame is read and cleared when the run finishes, so the next
 * launch can see a half-built state, throw away the partial export and start clean instead of
 * resuming into a file that does not exist.
 */
class JobJournal(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "job.txt")

    fun begin(uri: String) {
        runCatching {
            file.writeText(listOf("uri=${uri.takeLast(120)}", "stage=${PipelineStage.ANALYZING.name}", "started=${System.currentTimeMillis()}").joinToString("\n"))
        }
    }

    fun stage(stage: PipelineStage) {
        val existing = read() ?: return
        runCatching {
            file.writeText(existing.copy(stage = stage.name).let(::encode))
        }
    }

    fun finish() {
        runCatching { file.delete() }
    }

    fun current(): StaleJob? = read()

    /** Discards a run that did not finish, including any partial export it left behind. */
    fun cleanStale(): StaleJob? {
        val stale = read() ?: return null
        runCatching {
            File(context.cacheDir, "exports").listFiles()?.forEach { it.delete() }
        }
        runCatching { file.delete() }
        return stale
    }

    private fun read(): StaleJob? = runCatching {
        if (!file.exists()) return null
        val values = file.readLines()
            .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
            .toMap()
        val uri = values["uri"] ?: return null
        StaleJob(
            uri = uri,
            stage = values["stage"] ?: "UNKNOWN",
            startedAt = values["started"]?.toLongOrNull() ?: 0L,
        )
    }.getOrNull()

    private fun encode(job: StaleJob): String =
        listOf("uri=${job.uri}", "stage=${job.stage}", "started=${job.startedAt}").joinToString("\n")
}
