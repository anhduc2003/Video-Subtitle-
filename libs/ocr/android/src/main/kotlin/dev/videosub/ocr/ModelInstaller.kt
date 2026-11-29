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
 */
data class ModelBundleSpec(
    val id: String,
    val files: List<ModelFileSpec>,
    /** What the bundle makes the engine capable of, for the prompt that asks the person. */
    val description: String,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }

    companion object {
        /** PP-OCRv6 rec_small: 6 906 -> 18 710 characters, 3.89 % -> 2.50 % CER on our corpus. */
        val v6RecSmall = ModelBundleSpec(
            id = "v6-rec-small",
            description = "PP-OCRv6 accurate Chinese/Japanese/Latin recogniser",
            files = listOf(
                ModelFileSpec(
                    fileName = "PP-OCRv6_rec_small.onnx",
                    url = "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/rec/PP-OCRv6_rec_small.onnx",
                    sizeBytes = 21_234_383,
                    sha256 = "6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884",
                ),
            ),
        )
    }
}

/** Where an install stands. Every state is one the UI can render without guessing. */
sealed interface InstallState {
    /** Neither downloaded nor bundled — the accurate tier cannot run. */
    data object NotInstalled : InstallState

    /** Enough to say "this will download N MB" before anything is fetched. */
    data class Available(val bundleId: String, val bytes: Long, val description: String) : InstallState

    /** In progress: [bytesDownloaded] of [bytesTotal] for [fileName]. */
    data class Downloading(
        val fileName: String,
        val bytesDownloaded: Long,
        val bytesTotal: Long,
    ) : InstallState

    data object Verifying : InstallState

    data object Installed : InstallState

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
 *  - **the size is known before anything starts** — [requiredBytes] is a constant, and [state] is
 *    [InstallState.Available] with that number while nothing has been fetched;
 *  - **cancellable** — cancelling the calling coroutine deletes the partial file and leaves the
 *    bundled engine exactly as it was;
 *  - **retryable** — a failed or cancelled install can be restarted with no cleanup step;
 *  - **atomic** — the model is written to `<name>.part`, hashed while it streams, and only renamed
 *    into place after the size and SHA-256 match, so a half-file can never be picked up as a model;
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

    private val _state = MutableStateFlow<InstallState>(
        if (isInstalled()) InstallState.Installed
        else InstallState.Available(spec.id, spec.totalBytes, spec.description),
    )
    val state: StateFlow<InstallState> = _state.asStateFlow()

    /** Bytes the download will move. Safe to show in a dialog before asking. */
    val requiredBytes: Long get() = spec.totalBytes

    fun isInstalled(): Boolean = spec.files.all { file ->
        val f = File(targetDir, file.fileName)
        f.isFile && f.length() == file.sizeBytes
    }

    /** Remove the downloaded models; the bundled tier takes over immediately. */
    fun uninstall() {
        spec.files.forEach { File(targetDir, it.fileName).delete() }
        _state.value = if (isInstalled()) InstallState.Installed
        else InstallState.Available(spec.id, spec.totalBytes, spec.description)
    }

    /**
     * Fetch and verify every file. Returns true when the accurate tier is available afterwards.
     *
     * Cancelling the caller's coroutine aborts the transfer, deletes the partial file and throws
     * [kotlinx.coroutines.CancellationException]; the engine keeps running on what it already had.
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
                File(targetDir, file.fileName + PART).delete()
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
        val part = File(targetDir, file.fileName + PART)
        part.delete()
        _state.value = InstallState.Downloading(file.fileName, 0, file.sizeBytes)

        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        val connection = (URL(file.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept-Encoding", "identity")
        }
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
            val declared = connection.contentLengthLong
            if (declared > 0 && declared != file.sizeBytes) {
                _state.value = InstallState.Failed(
                    file.fileName,
                    "server says $declared bytes, expected ${file.sizeBytes}",
                    retryable = false,
                )
                return false
            }
            connection.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var sinceYield = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        received += read
                        sinceYield += read
                        if (received > file.sizeBytes) {
                            part.delete()
                            _state.value = InstallState.Failed(
                                file.fileName,
                                "server sent more than the declared ${file.sizeBytes} bytes",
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
            part.delete()
            _state.value = InstallState.Failed(
                file.fileName,
                e.message ?: e.javaClass.simpleName,
                retryable = true,
            )
            return false
        } finally {
            connection.disconnect()
        }

        _state.value = InstallState.Verifying
        if (received != file.sizeBytes) {
            part.delete()
            _state.value = InstallState.Failed(
                file.fileName,
                "downloaded $received bytes, expected ${file.sizeBytes}",
                retryable = true,
            )
            return false
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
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
            // rename fails across filesystems; both files are in the same directory, so this is a
            // real failure and copying would risk leaving a partial model in place
            part.delete()
            _state.value = InstallState.Failed(file.fileName, "cannot move model into place", retryable = true)
            return false
        }
        _state.value = InstallState.Downloading(file.fileName, file.sizeBytes, file.sizeBytes)
        return true
    }

    private companion object {
        const val PART = ".part"
    }
}
