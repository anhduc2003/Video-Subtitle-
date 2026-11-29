package dev.videosub.ocr

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * One downloadable model file, pinned by size and SHA-256.
 *
 * The sizes and hashes are the whole point: a truncated or swapped model must be rejected before it
 * replaces anything, because the failure mode otherwise is an engine that loads and returns
 * plausible garbage.
 */
data class ModelFileSpec(
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

/**
 * The files that turn the bundled engine into the accurate one. PP-OCRv6's recogniser carries its
 * dictionary inside the ONNX metadata, so an install is a single file with a single hash.
 *
 * The default host is this project's own GitHub release rather than ModelScope: the person using the
 * app is in Vietnam, where a Chinese CDN is not reliably reachable, and a 21 MB download that times
 * out is a feature that does not exist. [fromModelScope] is kept as a documented alternative.
 */
data class ModelBundleSpec(
    val id: String,
    val files: List<ModelFileSpec>,
    /** What the bundle makes the engine capable of, for the prompt that asks the person. */
    val description: String,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }

    companion object {
        private const val REC_SMALL_SIZE = 21_234_383L
        private const val REC_SMALL_SHA256 = "6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884"

        /** PP-OCRv6 rec_small: 6 904 -> 18 710 characters, 4.72 % -> 2.50 % CER on our corpus. */
        val v6RecSmall = ModelBundleSpec(
            id = "v6-rec-small",
            description = "PP-OCRv6 accurate Chinese/Japanese/Latin recogniser",
            files = listOf(
                ModelFileSpec(
                    fileName = "PP-OCRv6_rec_small.onnx",
                    url = "https://github.com/anhduc2003/Video-Subtitle-/releases/download/ocr-models-v6/PP-OCRv6_rec_small.onnx",
                    sizeBytes = REC_SMALL_SIZE,
                    sha256 = REC_SMALL_SHA256,
                ),
            ),
        )

        /** The upstream copy, for a build that would rather depend on RapidOCR's own hosting. */
        val v6RecSmallFromModelScope = v6RecSmall.copy(
            id = "v6-rec-small-modelscope",
            files = listOf(
                v6RecSmall.files[0].copy(
                    url = "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/rec/PP-OCRv6_rec_small.onnx",
                ),
            ),
        )
    }
}

/** Where an install stands. Every state is one the UI can render without guessing. */
sealed interface InstallState {
    /** Neither downloaded nor bundled — the accurate tier cannot run. */
    data object NotInstalled : InstallState

    /**
     * Nothing has been fetched. [bytes] is what the transfer still has to move — the whole file on a
     * first attempt, the un-downloaded remainder when an interrupted transfer is resumed.
     */
    data class Available(val bundleId: String, val bytes: Long, val description: String) : InstallState

    /** In progress: [bytesDownloaded] of [bytesTotal] for [fileName], including any resumed prefix. */
    data class Downloading(
        val fileName: String,
        val bytesDownloaded: Long,
        val bytesTotal: Long,
    ) : InstallState

    data object Verifying : InstallState

    data object Installed : InstallState

    /**
     * The transfer stopped but the bytes are still on disk, so a retry continues from here rather
     * than from zero. [discardPartial] throws them away when the person would rather not keep them.
     */
    data class Interrupted(val fileName: String, val bytesKept: Long, val message: String) : InstallState

    /**
     * Nothing was replaced. [retryable] is true for anything the person could fix by trying again
     * (network, timeout, truncated body) and false when the download itself is wrong (hash mismatch,
     * size mismatch, HTTP 404), because retrying the same wrong bytes only wastes their data.
     */
    data class Failed(val fileName: String, val message: String, val retryable: Boolean, val httpCode: Int? = null) : InstallState

    data object Cancelled : InstallState
}

/**
 * Downloads the accurate recogniser into `filesDir/ocr-models`, where [OverlayModelSource] prefers
 * it over the bundled one.
 *
 * Constraints this is written to:
 *  - **the size is known before anything starts** — [requiredBytes] and [remainingBytes] are exact,
 *    and [state] is [InstallState.Available] with that number while nothing has been fetched;
 *  - **resumable** — an interrupted transfer keeps its `.part` file and the next [install] asks the
 *    server for the remainder with a `Range` request, so a phone that loses a metered connection does
 *    not pay for the same bytes twice;
 *  - **cancellable** — cancelling the calling coroutine stops the transfer, keeps the bytes on disk
 *    for a later resume, and leaves the bundled engine exactly as it was; [discardPartial] deletes them;
 *  - **retryable** — a failed or cancelled install can be restarted with no cleanup step;
 *  - **atomic** — the model is written to `<name>.part` and only renamed into place after the size
 *    and SHA-256 match, so a half-file can never be picked up as a model;
 *  - **no silent network** — nothing here runs unless [install] is called.
 */
class ModelInstaller(
    private val context: Context,
    private val spec: ModelBundleSpec = ModelBundleSpec.v6RecSmall,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val targetDir: File = File(context.filesDir, "ocr-models"),
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000,
) {

    private val _state = MutableStateFlow<InstallState>(idleState())
    val state: StateFlow<InstallState> = _state.asStateFlow()

    /** Bytes a first attempt will move. Safe to show in a dialog before asking. */
    val requiredBytes: Long get() = spec.totalBytes

    /** Bytes still to move: the whole download, minus anything an interrupted attempt already got. */
    val remainingBytes: Long
        get() = spec.files.sumOf { file ->
            val kept = partialFile(file).length()
            (file.sizeBytes - kept).coerceAtLeast(0)
        }

    fun isInstalled(): Boolean = spec.files.all { file ->
        val f = File(targetDir, file.fileName)
        f.isFile && f.length() == file.sizeBytes
    }

    /** Remove downloaded models and any partial transfer; the bundled tier takes over immediately. */
    fun uninstall() {
        spec.files.forEach {
            File(targetDir, it.fileName).delete()
            partialFile(it).delete()
        }
        _state.value = idleState()
    }

    /** Throw away a kept partial transfer, so the next attempt starts from zero. */
    fun discardPartial() {
        spec.files.forEach { partialFile(it).delete() }
        _state.value = idleState()
    }

    private fun idleState(): InstallState = when {
        isInstalled() -> InstallState.Installed
        remainingBytes < requiredBytes -> {
            val partial = spec.files.map { partialFile(it) }.firstOrNull { it.length() > 0 }
            InstallState.Interrupted(
                partial?.name?.removeSuffix(PART) ?: "",
                partial?.length() ?: 0,
                "an earlier download stopped part way",
            )
        }
        else -> InstallState.Available(spec.id, requiredBytes, spec.description)
    }

    private fun partialFile(file: ModelFileSpec) = File(targetDir, file.fileName + PART)

    /**
     * Fetch and verify every file, resuming where a previous attempt stopped. Returns true when the
     * accurate tier is available afterwards.
     *
     * Cancelling the caller's coroutine aborts the transfer and keeps the bytes already received, so
     * the next call continues from there; the engine keeps running on what it already had.
     */
    suspend fun install(): Boolean = withContext(dispatcher) {
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            _state.value = InstallState.Failed("", "cannot create ${targetDir.path}", retryable = true)
            return@withContext false
        }
        for (file in spec.files) {
            if (isInstalled()) continue
            val ok = try {
                downloadOne(file)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.value = InstallState.Cancelled
                throw e
            }
            if (!ok) return@withContext false
        }
        _state.value = InstallState.Installed
        true
    }

    private suspend fun downloadOne(file: ModelFileSpec): Boolean {
        val target = File(targetDir, file.fileName)
        val part = partialFile(file)
        val resumeFrom = DownloadResume.start(part.length(), file.sizeBytes)
        if (resumeFrom == null) part.delete()

        _state.value = InstallState.Downloading(file.fileName, resumeFrom ?: 0, file.sizeBytes)

        val connection = (URL(file.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept-Encoding", "identity")
            if (resumeFrom != null) setRequestProperty("Range", "bytes=$resumeFrom-")
        }
        var received = resumeFrom ?: 0L
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                _state.value = InstallState.Failed(
                    file.fileName,
                    "HTTP $code from ${file.url}",
                    retryable = code >= 500 || code == 408 || code == 429,
                    httpCode = code,
                )
                return false
            }
            // a 200 to a ranged request means the server ignored the range: start over, do not append
            val appending = resumeFrom != null && code == HttpURLConnection.HTTP_PARTIAL
            if (resumeFrom != null && !appending) {
                part.delete()
                received = 0
            }
            val expectedBody = file.sizeBytes - received
            val declared = connection.contentLengthLong
            if (declared > 0 && declared != expectedBody) {
                _state.value = InstallState.Failed(
                    file.fileName,
                    "server says $declared bytes, expected $expectedBody",
                    retryable = false,
                )
                return false
            }
            connection.inputStream.use { input ->
                FileOutputStream(part, appending).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var sinceYield = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        sinceYield += read
                        if (received > file.sizeBytes) {
                            part.delete()
                            _state.value = InstallState.Failed(
                                file.fileName,
                                "server sent more than the expected ${file.sizeBytes} bytes",
                                retryable = false,
                            )
                            return false
                        }
                        if (sinceYield >= 512 * 1024) {
                            sinceYield = 0
                            _state.value = InstallState.Downloading(file.fileName, received, file.sizeBytes)
                        }
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
        } catch (e: IOException) {
            _state.value = InstallState.Interrupted(
                file.fileName,
                part.length(),
                e.message ?: e.javaClass.simpleName,
            )
            return false
        } finally {
            connection.disconnect()
        }

        _state.value = InstallState.Verifying
        if (part.length() != file.sizeBytes) {
            _state.value = InstallState.Interrupted(
                file.fileName,
                part.length(),
                "stopped at ${part.length()} of ${file.sizeBytes} bytes",
            )
            return false
        }
        val actual = sha256Of(part)
        if (!actual.equals(file.sha256, ignoreCase = true)) {
            part.delete()
            _state.value = InstallState.Failed(
                file.fileName,
                "sha256 $actual does not match ${file.sha256}",
                retryable = false,
            )
            return false
        }
        if (!part.renameTo(target)) {
            // both files are in the same directory, so a failed rename is a real failure: copying
            // instead could leave a partial model where the engine would pick it up
            _state.value = InstallState.Failed(file.fileName, "cannot move model into place", retryable = true)
            return false
        }
        _state.value = InstallState.Downloading(file.fileName, file.sizeBytes, file.sizeBytes)
        return true
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { raf ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = raf.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val PART = ".part"
    }
}

/**
 * Whether a partial transfer can be continued, and from where.
 *
 * Separated out and tested on its own because an off-by-one here does not fail loudly: it appends the
 * remainder at the wrong offset and produces a file of exactly the right size that is wrong in the
 * middle, which only the SHA-256 would catch.
 */
object DownloadResume {

    /**
     * The first byte to request, or null to start from zero.
     *
     * A `.part` shorter than the model is a resume; one that is empty, negative, or already at or past
     * the model's size is not (the last case means the file is corrupt or from another version).
     */
    fun start(partialBytes: Long, totalBytes: Long): Long? =
        if (partialBytes in 1 until totalBytes) partialBytes else null
}
