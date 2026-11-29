package dev.videosub.vi.ocr

import android.content.Context
import dev.videosub.ocr.InstallState
import dev.videosub.ocr.ModelInstaller
import dev.videosub.ocr.ModelPolicy
import dev.videosub.ocr.OcrSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * [OcrModelManager] over the library's [ModelInstaller].
 *
 * The installer owns the transfer; this owns the app's side of it: one coroutine the person can
 * cancel, the session's "later" answer, and the reload that makes an installed model take effect in
 * the engine that is already running.
 */
class LibraryOcrModelManager(
    context: Context,
    private val engine: PpOcrTextEngine,
    private val onNote: (String) -> Unit,
) : OcrModelManager {

    private val installer = ModelInstaller(context.applicationContext)
    private val settings = OcrSettings(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(installer.state.value.toApp(installer))
    override val state: StateFlow<OcrModelState> = _state.asStateFlow()

    private val _deferred = MutableStateFlow(false)
    override val deferred: StateFlow<Boolean> = _deferred.asStateFlow()

    private var job: Job? = null

    init {
        scope.launch {
            installer.state.collect { libraryState -> _state.value = libraryState.toApp(installer) }
        }
        onNote("model install: ${describe(_state.value)}, remaining ${installer.remainingBytes} bytes")
    }

    override val policy: OcrModelPolicy
        get() = if (settings.policy == ModelPolicy.FAST) OcrModelPolicy.FAST else OcrModelPolicy.AUTO

    override val requiredBytes: Long
        get() = installer.requiredBytes

    override val remainingBytes: Long
        get() = installer.remainingBytes

    override fun startInstall() {
        if (job?.isActive == true) return
        _deferred.value = false
        job = scope.launch {
            onNote("model install: starting, ${installer.remainingBytes} of ${installer.requiredBytes} bytes to fetch")
            val installed = try {
                installer.install()
            } catch (cancelled: CancellationException) {
                onNote("model install: cancelled with ${installer.remainingBytes} bytes kept for a retry")
                throw cancelled
            } catch (failure: Throwable) {
                onNote("model install: failed (${failure.javaClass.simpleName}: ${failure.message})")
                false
            }
            if (!installed) {
                onNote("model install: not installed; the bundled tier keeps reading")
                return@launch
            }
            onNote("model install: verified ${installer.requiredBytes} bytes; reloading the engine")
            engine.reloadModels()
            onNote("model install: engine now reading with ${engine.activeModel() ?: "unknown"}")
        }
    }

    override fun cancel() {
        job?.cancel()
        onNote("model install: stopped on request")
    }

    override fun defer() {
        _deferred.value = true
    }

    override fun discardPartial() {
        installer.discardPartial()
        onNote("model install: partial transfer discarded")
    }

    override fun uninstall() {
        installer.uninstall()
        onNote("model install: removed; the bundled tier reads again")
    }

    override fun setPolicy(policy: OcrModelPolicy) {
        settings.policy = when (policy) {
            OcrModelPolicy.AUTO -> ModelPolicy.AUTO
            OcrModelPolicy.FAST -> ModelPolicy.FAST
        }
        onNote("model install: policy ${settings.policy}")
    }

    private fun describe(state: OcrModelState): String = when (state) {
        OcrModelState.Unsupported -> "no installer"
        is OcrModelState.Available -> "available, ${state.bytes} bytes"
        is OcrModelState.Interrupted -> "interrupted, ${state.kept} bytes kept"
        is OcrModelState.Downloading -> "downloading ${state.downloaded}/${state.total}"
        OcrModelState.Verifying -> "verifying"
        OcrModelState.Installed -> "installed"
        is OcrModelState.Failed -> "failed: ${state.message}"
        OcrModelState.Cancelled -> "cancelled"
    }
}

/** Translate the library's state into the one the screen renders, so no screen imports the library. */
private fun InstallState.toApp(installer: ModelInstaller): OcrModelState = when (this) {
    InstallState.NotInstalled -> OcrModelState.Available(installer.remainingBytes)
    is InstallState.Available -> OcrModelState.Available(bytes)
    is InstallState.Downloading -> OcrModelState.Downloading(bytesDownloaded, bytesTotal)
    InstallState.Verifying -> OcrModelState.Verifying
    InstallState.Installed -> OcrModelState.Installed
    is InstallState.Interrupted -> OcrModelState.Interrupted(bytesKept, installer.remainingBytes)
    is InstallState.Failed -> OcrModelState.Failed(message, retryable)
    InstallState.Cancelled -> OcrModelState.Cancelled
}
