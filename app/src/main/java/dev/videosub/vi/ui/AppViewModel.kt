package dev.videosub.vi.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.videosub.vi.AppContainer
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.data.SrtWriter
import dev.videosub.vi.pipeline.MaskStyle
import dev.videosub.vi.pipeline.NoSubtitlesFoundException
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.PipelineException
import dev.videosub.vi.pipeline.PipelineStage
import dev.videosub.vi.pipeline.ProbeFailure
import dev.videosub.vi.pipeline.ProcessRequest
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.pipeline.UnsupportedVideoException
import dev.videosub.vi.pipeline.VideoFrameSource
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The single state machine for the flow. Every screen transition happens here; the composables only
 * render state and call back, which keeps the process alive across configuration changes and makes
 * cancellation a property of the view model rather than of a composition.
 */
class AppViewModel(private val container: AppContainer) : ViewModel() {

    private val _screen = MutableStateFlow<ScreenState>(ScreenState.Picking)
    val screen: StateFlow<ScreenState> = _screen.asStateFlow()

    private val _notices = MutableSharedFlow<UiNotice>(extraBufferCapacity = 4)
    val notices: SharedFlow<UiNotice> = _notices.asSharedFlow()

    val settings: StateFlow<AppSettings> = container.settings.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = container.settings.initial,
    )

    private var work: Job? = null

    fun selectVideo(uri: String) {
        work?.cancel()
        _screen.value = ScreenState.Preparing
        work = viewModelScope.launch {
            val info = try {
                container.pipeline.inspect(uri)
            } catch (e: UnsupportedVideoException) {
                _screen.value = ScreenState.Failed(e.probeFailure.toLoadFailure())
                return@launch
            } catch (e: Exception) {
                _screen.value = ScreenState.Failed(LoadFailure.UNKNOWN)
                return@launch
            }

            val preview = withContext(Dispatchers.IO) { loadPreview(info) }
            val saved = container.bands.load(info.uri)
            _screen.value = ScreenState.Review(
                info = info,
                preview = preview,
                band = saved,
                detecting = saved == null,
            )
            if (saved == null) detectBand(info)
        }
    }

    fun retryBandDetection() {
        val review = _screen.value as? ScreenState.Review ?: return
        if (review.detecting) return
        _screen.value = review.copy(detecting = true, problem = null)
        work = viewModelScope.launch { detectBand(review.info) }
    }

    private suspend fun detectBand(info: VideoInfo) {
        val timeline = runCatching { container.pipeline.detectTimeline(info) }.getOrNull()
        val detected = timeline?.fallbackBand
        val current = _screen.value as? ScreenState.Review ?: return
        if (current.info.uri != info.uri) return
        val band = detected ?: current.band ?: SubtitleBand.default()
        _screen.value = current.copy(
            band = band,
            detecting = false,
            autoBandFailed = detected == null,
        )
    }

    fun updateBand(band: SubtitleBand) {
        val review = _screen.value as? ScreenState.Review ?: return
        _screen.value = review.copy(band = band.clampToFrame(), problem = null)
    }

    fun chooseScript(script: OcrScript) {
        val review = _screen.value as? ScreenState.Review ?: return
        _screen.value = review.copy(script = script, problem = null)
    }

    fun start() {
        val review = _screen.value as? ScreenState.Review ?: return
        val band = review.band ?: return
        val current = settings.value
        val option = container.providerOptions.firstOrNull { it.id == current.providerId }
        if (option?.requiresApiKey == true && !current.hasApiKey) {
            _screen.value = review.copy(problem = ReviewProblem.API_KEY_MISSING)
            return
        }

        work = viewModelScope.launch {
            container.bands.save(review.info.uri, band)
            _screen.value = ScreenState.Processing(review.info, band, PipelineStage.ANALYZING, 0)
            try {
                val provider = container.createProvider(current)
                val result = container.pipeline.process(
                    ProcessRequest(
                        info = review.info,
                        band = band,
                        provider = provider,
                        maskStyle = current.maskStyle,
                        script = review.script,
                    ),
                ) { progress ->
                    val state = _screen.value
                    if (state is ScreenState.Processing) {
                        _screen.value = state.copy(stage = progress.stage, percent = progress.percent)
                    }
                }
                _screen.value = ScreenState.Result(result)
            } catch (cancelled: CancellationException) {
                _screen.value = review.copy(problem = null)
                _notices.tryEmit(UiNotice.CANCELLED)
                throw cancelled
            } catch (noSubtitles: NoSubtitlesFoundException) {
                _screen.value = review.copy(problem = ReviewProblem.NO_SUBTITLES)
            } catch (failure: PipelineException) {
                _screen.value = review.copy(problem = failure.toReviewProblem())
            } catch (error: Exception) {
                _screen.value = review.copy(problem = ReviewProblem.GENERIC)
            }
        }
    }

    fun cancel() {
        work?.cancel()
        work = null
    }

    fun reset() {
        work?.cancel()
        work = null
        _screen.value = ScreenState.Picking
    }

    fun backToReview() {
        work?.cancel()
        _screen.value = ScreenState.Picking
    }

    fun notifyShareUnavailable() {
        _notices.tryEmit(UiNotice.SHARE_UNSUPPORTED)
    }

    fun saveSrt() {
        val result = (_screen.value as? ScreenState.Result)?.result ?: return
        viewModelScope.launch {
            val saved = runCatching {
                container.publisher.saveSrt(SrtWriter.write(result.cues), result.published.displayName)
            }.isSuccess
            _notices.tryEmit(if (saved) UiNotice.SRT_SAVED else UiNotice.SRT_FAILED)
        }
    }

    fun chooseProvider(providerId: String) {
        viewModelScope.launch { container.settings.setProvider(providerId) }
        val review = _screen.value as? ScreenState.Review
        if (review != null) _screen.value = review.copy(problem = null)
    }

    fun chooseMaskStyle(style: MaskStyle) {
        viewModelScope.launch { container.settings.setMaskStyle(style) }
    }

    fun saveCloudSettings(baseUrl: String, model: String, apiKey: String?) {
        viewModelScope.launch {
            container.settings.setEndpoint(settings.value.providerId, baseUrl, model)
            if (apiKey != null) container.settings.saveApiKey(apiKey)
            val review = _screen.value as? ScreenState.Review
            if (review != null) _screen.value = review.copy(problem = null)
        }
    }

    fun clearApiKey() {
        viewModelScope.launch { container.settings.clearApiKey() }
    }

    private fun loadPreview(info: VideoInfo): Bitmap? = runCatching {
        VideoFrameSource(container.context, info).use { source ->
            val timeMs = (info.durationMs * 0.12).toLong().coerceAtLeast(500L)
            source.frameAt(timeMs, targetWidth = PREVIEW_WIDTH)
        }
    }.getOrNull()

    private fun ProbeFailure.toLoadFailure(): LoadFailure = when (this) {
        ProbeFailure.UNREADABLE -> LoadFailure.UNREADABLE
        ProbeFailure.NO_VIDEO_TRACK -> LoadFailure.NO_VIDEO_TRACK
        ProbeFailure.UNSUPPORTED_CODEC -> LoadFailure.UNSUPPORTED_CODEC
        ProbeFailure.EMPTY -> LoadFailure.EMPTY
    }

    private fun PipelineException.toReviewProblem(): ReviewProblem = when (stage) {
        PipelineStage.READING_SUBTITLES -> ReviewProblem.NO_SUBTITLES
        PipelineStage.TRANSLATING -> ReviewProblem.TRANSLATION_FAILED
        PipelineStage.RENDERING -> ReviewProblem.RENDER_FAILED
        else -> ReviewProblem.GENERIC
    }

    companion object {
        private const val PREVIEW_WIDTH = 720

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(container) }
        }
    }
}
