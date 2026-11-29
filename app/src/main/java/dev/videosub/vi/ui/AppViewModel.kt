package dev.videosub.vi.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.videosub.vi.AppContainer
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.data.CrashReport
import dev.videosub.vi.data.SrtWriter
import dev.videosub.vi.pipeline.Cue
import dev.videosub.vi.pipeline.MaskStyle
import dev.videosub.vi.pipeline.NoSubtitlesFoundException
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.PipelineException
import dev.videosub.vi.pipeline.PipelineStage
import dev.videosub.vi.pipeline.ProbeFailure
import dev.videosub.vi.pipeline.ProcessRequest
import dev.videosub.vi.pipeline.ProcessResult
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.UnsupportedVideoException
import dev.videosub.vi.pipeline.VideoFrameSource
import dev.videosub.vi.pipeline.VideoInfo
import dev.videosub.vi.render.SubtitlePainter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** A recent video plus the frame the home screen shows for it. */
data class RecentThumb(val video: RecentVideo, val thumbnail: Bitmap?)

/**
 * The single state machine for the flow. Every screen transition happens here; the composables only
 * render state and call back, which keeps the process alive across configuration changes and makes
 * cancellation a property of the view model rather than of a composition.
 */
class AppViewModel(private val container: AppContainer) : ViewModel(), ProcessingTelemetry {

    private val _screen = MutableStateFlow<ScreenState>(ScreenState.Picking)
    val screen: StateFlow<ScreenState> = _screen.asStateFlow()

    private val _notices = MutableSharedFlow<UiNotice>(extraBufferCapacity = 4)
    val notices: SharedFlow<UiNotice> = _notices.asSharedFlow()

    private val _recentVideos = MutableStateFlow<List<RecentThumb>>(emptyList())
    val recentVideos: StateFlow<List<RecentThumb>> = _recentVideos.asStateFlow()

    private val _lastCrash = MutableStateFlow<CrashReport?>(null)
    val lastCrash: StateFlow<CrashReport?> = _lastCrash.asStateFlow()

    val settings: StateFlow<AppSettings> = container.settings.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = container.settings.initial,
    )

    private val recents = RecentVideoStore(container.context)

    private var work: Job? = null
    private var ticker: Job? = null

    /** The frame already decoded for the review screen; reused as the thumbnail for the gallery. */
    private var lastPreview: Bitmap? = null

    init {
        launchIo {
            val stored = recents.load()
            _recentVideos.value = stored.map { record ->
                RecentThumb(record, record.thumbnailPath?.let { decodeThumbnail(it) })
            }
            _lastCrash.value = container.crashRecorder.latest()
        }
    }

    // ---- flow ---------------------------------------------------------------------------------

    fun selectVideo(uri: String) {
        work?.cancel()
        stopTicker()
        lastPreview = null
        _screen.value = ScreenState.Preparing(null)
        work = launchIo {
            val info = try {
                container.pipeline.inspect(uri)
            } catch (denied: SecurityException) {
                _screen.value = ScreenState.Failed(LoadFailure.NO_ACCESS)
                return@launchIo
            } catch (unsupported: UnsupportedVideoException) {
                _screen.value = ScreenState.Failed(unsupported.probeFailure.toLoadFailure())
                return@launchIo
            } catch (error: Throwable) {
                container.sessionLog.note("probe", "${error.javaClass.simpleName}: ${error.message}")
                _screen.value = ScreenState.Failed(LoadFailure.UNKNOWN)
                return@launchIo
            }

            _screen.value = ScreenState.Preparing(info.displayName)
            val preview = withContext(Dispatchers.IO) { loadPreview(info) }
            lastPreview = preview
            val saved = runCatching { container.bands.load(info.uri) }.getOrNull()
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
        work = launchIo { detectBand(review.info) }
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
            coverage = timeline?.toCoverage(),
        )
    }

    private fun SubtitleTimeline.toCoverage(): Coverage? {
        val runs = tracks.filter { it.boxes.isNotEmpty() }
        if (runs.isEmpty()) return null
        return Coverage(
            captionRuns = runs.size,
            firstMs = runs.minOf { it.startMs },
            lastMs = runs.maxOf { it.endMs },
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

        work = launchIo {
            runCatching { container.bands.save(review.info.uri, band) }
            val startedAt = System.currentTimeMillis()
            _screen.value = ScreenState.Processing(review.info, band, PipelineStage.ANALYZING, 0)
            startTicker(startedAt)
            try {
                val provider = container.createProvider(current)
                val result = container.pipeline.process(
                    ProcessRequest(
                        info = review.info,
                        band = band,
                        provider = provider,
                        maskStyle = current.maskStyle,
                        script = review.script,
                        cueProgress = ::onCueProgress,
                    ),
                ) { progress ->
                    val state = _screen.value
                    if (state is ScreenState.Processing) {
                        // The stage machine can already report "142/496" in its detail line; reading it
                        // here keeps the counter alive until the pipeline calls [onCueProgress].
                        val counts = CUE_COUNTS.find(progress.detail.orEmpty())
                        _screen.value = state.copy(
                            stage = progress.stage,
                            percent = progress.percent,
                            cueRead = counts?.groupValues?.get(1)?.toIntOrNull() ?: state.cueRead,
                            cueTotal = counts?.groupValues?.get(2)?.toIntOrNull() ?: state.cueTotal,
                        )
                    }
                }
                stopTicker()
                val (before, after) = withContext(Dispatchers.IO) { buildResultFrames(result, current.maskStyle) }
                _screen.value = ScreenState.Result(result, before, after)
                rememberResult(result)
            } catch (cancelled: CancellationException) {
                stopTicker()
                _screen.value = review.copy(problem = null)
                _notices.tryEmit(UiNotice.CANCELLED)
                throw cancelled
            } catch (noSubtitles: NoSubtitlesFoundException) {
                stopTicker()
                _screen.value = review.copy(problem = ReviewProblem.NO_SUBTITLES)
            } catch (failure: PipelineException) {
                stopTicker()
                if (failure.stage == PipelineStage.RENDERING) {
                    _screen.value = ScreenState.ExportFailed(
                        info = review.info,
                        message = failure.message ?: "",
                        log = logText(failure),
                    )
                } else {
                    _screen.value = review.copy(problem = failure.toReviewProblem())
                }
            } catch (error: Throwable) {
                stopTicker()
                container.sessionLog.note("run", "${error.javaClass.simpleName}: ${error.message}")
                _screen.value = review.copy(problem = ReviewProblem.GENERIC)
            }
        }
    }

    fun cancel() {
        work?.cancel()
        work = null
        stopTicker()
    }

    fun reset() {
        work?.cancel()
        work = null
        stopTicker()
        _screen.value = ScreenState.Picking
    }

    fun backToReview() = reset()

    // ---- results ------------------------------------------------------------------------------

    fun shareResult() {
        val published = currentPublished() ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(published))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            container.context.startActivity(
                Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (missing: ActivityNotFoundException) {
            _notices.tryEmit(UiNotice.SHARE_UNSUPPORTED)
        }
    }

    /**
     * The pipeline has already written the export into the gallery, so this opens it there: the point
     * of the button is that the person can see the file exists outside the app.
     */
    fun saveResult() {
        val published = currentPublished() ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(published), "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            container.context.startActivity(intent)
        } catch (missing: ActivityNotFoundException) {
            _notices.tryEmit(UiNotice.SAVED)
        }
    }

    /**
     * The cue list on the result screen is the quality check: tapping a line moves the comparison
     * above it to that moment, so the person never has to watch eleven minutes to trust the export.
     */
    fun selectCue(index: Int) {
        val state = _screen.value as? ScreenState.Result ?: return
        val cue = state.result.cues.getOrNull(index) ?: return
        _screen.value = state.copy(selectedCue = index)
        launchIo {
            val atMs = cue.startMs + minOf(400L, cue.durationMs / 2)
            val (before, after) = withContext(Dispatchers.IO) {
                framePairAt(state.result, settings.value.maskStyle, atMs)
            }
            val current = _screen.value as? ScreenState.Result ?: return@launchIo
            if (current.result != state.result || current.selectedCue != index) return@launchIo
            _screen.value = current.copy(before = before, after = after)
        }
    }

    fun replay(video: RecentVideo) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(video.publishedUri), "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { container.context.startActivity(intent) }
    }

    fun exportSrt() {
        val result = (_screen.value as? ScreenState.Result)?.result ?: return
        launchIo {
            val saved = runCatching {
                container.publisher.saveSrt(
                    SrtWriter.write(result.cues),
                    result.published.displayName,
                )
            }.isSuccess
            _notices.tryEmit(if (saved) UiNotice.SRT_SAVED else UiNotice.SRT_FAILED)
        }
    }

    fun shareCrashLog() {
        val report = _lastCrash.value ?: return
        runCatching {
            container.context.startActivity(
                container.crashRecorder.shareIntent(report).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun dismissCrashLog() {
        _lastCrash.value?.let { report ->
            launchIo { runCatching { container.crashRecorder.acknowledge(report) } }
        }
        _lastCrash.value = null
    }

    // ---- settings -----------------------------------------------------------------------------

    fun chooseProvider(providerId: String) {
        launchIo { container.settings.setProvider(providerId) }
        val review = _screen.value as? ScreenState.Review
        if (review != null) _screen.value = review.copy(problem = null)
    }

    fun chooseMaskStyle(style: MaskStyle) {
        launchIo { container.settings.setMaskStyle(style) }
    }

    fun saveCloudSettings(baseUrl: String, model: String, apiKey: String?) {
        launchIo {
            container.settings.setEndpoint(settings.value.providerId, baseUrl, model)
            if (!apiKey.isNullOrBlank()) container.settings.saveApiKey(apiKey)
            val review = _screen.value as? ScreenState.Review
            if (review != null) _screen.value = review.copy(problem = null)
        }
    }

    fun clearApiKey() {
        launchIo { container.settings.clearApiKey() }
    }

    // ---- telemetry from the pipeline ----------------------------------------------------------

    override fun onCueProgress(read: Int, total: Int) {
        if (total <= 0) return
        val state = _screen.value as? ScreenState.Processing ?: return
        _screen.value = state.copy(
            cueRead = read.coerceIn(0, total),
            cueTotal = total,
        )
    }

    // ---- internals ----------------------------------------------------------------------------

    private fun currentPublished(): String? = when (val state = _screen.value) {
        is ScreenState.Result -> state.result.published.uri
        is ScreenState.ExportFailed -> null
        else -> null
    }

    private fun launchIo(block: suspend () -> Unit): Job = viewModelScope.launch(container.crashHandler) {
        block()
    }

    private fun startTicker(startedAt: Long) {
        stopTicker()
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(TICK_MS)
                val state = _screen.value as? ScreenState.Processing ?: break
                _screen.value = state.copy(elapsedMs = System.currentTimeMillis() - startedAt)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private fun loadPreview(info: VideoInfo): Bitmap? = runCatching {
        VideoFrameSource(container.context, info).use { source ->
            val atMs = firstCueTime ?: (info.durationMs * 0.12).toLong().coerceAtLeast(500L)
            source.frameAt(atMs, targetWidth = PREVIEW_WIDTH)
        }
    }.getOrNull()

    private var firstCueTime: Long? = null

    /**
     * Two frames for the result screen: the original at a moment with a subtitle, and the same frame
     * with the translated line painted by the renderer's own painter — so what the screen compares is
     * the export's actual output, not a mock-up of it.
     */
    private fun buildResultFrames(result: ProcessResult, maskStyle: MaskStyle): Pair<Bitmap?, Bitmap?> =
        framePairAt(result, maskStyle, result.previewTimeMs())

    private fun ProcessResult.previewTimeMs(): Long {
        val cue = cues.cuesWithText()
        return cue?.let { it.startMs + minOf(400L, it.durationMs / 2) }
            ?: (info.durationMs * 0.12).toLong().coerceAtLeast(500L)
    }

    private fun framePairAt(
        result: ProcessResult,
        maskStyle: MaskStyle,
        atMs: Long,
    ): Pair<Bitmap?, Bitmap?> {
        val before = runCatching {
            VideoFrameSource(container.context, result.info).use { source ->
                source.frameAt(atMs, targetWidth = PREVIEW_WIDTH)
            }
        }.getOrNull() ?: return null to null

        val after = runCatching {
            val copy = before.copy(Bitmap.Config.ARGB_8888, true) ?: return null to null
            val canvas = Canvas(copy)
            SubtitlePainter(
                fallbackBox = SubtitleBox.fromBand(result.band),
                cues = result.cues,
                maskStyle = maskStyle,
                maskColor = result.band.maskColor,
            ).draw(canvas, atMs)
            copy
        }.getOrNull()
        return before to after
    }

    private fun List<Cue>.cuesWithText(): Cue? = firstOrNull { it.displayText().isNotBlank() }

    private fun rememberResult(result: ProcessResult) {
        val thumbnailPath = runCatching { writeThumbnail(lastPreview) }.getOrNull()
        val record = RecentVideo(
            publishedUri = result.published.uri,
            sourceUri = result.info.uri,
            displayName = result.published.displayName,
            durationMs = result.info.durationMs,
            sizeBytes = result.published.sizeBytes,
            cueCount = result.cues.size,
            finishedAtMs = System.currentTimeMillis(),
            thumbnailPath = thumbnailPath,
        )
        val next = runCatching { recents.record(record) }.getOrDefault(emptyList())
        _recentVideos.value = next.map { entry ->
            RecentThumb(entry, entry.thumbnailPath?.let { decodeThumbnail(it) })
        }
    }

    private fun writeThumbnail(bitmap: Bitmap?): String? {
        if (bitmap == null) return null
        val directory = File(container.context.filesDir, "recents").apply { mkdirs() }
        val file = File(directory, "thumb-${System.currentTimeMillis()}.jpg")
        return runCatching {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            file.absolutePath
        }.getOrNull()
    }

    private fun decodeThumbnail(path: String): Bitmap? = runCatching {
        android.graphics.BitmapFactory.decodeFile(path)
    }.getOrNull()

    private fun logText(failure: PipelineException): String = buildString {
        appendLine("${failure.javaClass.simpleName}: ${failure.message}")
        appendLine("stage: ${failure.stage}")
        appendLine()
        append(container.sessionLog.tail())
    }.trim()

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
        private const val TICK_MS = 1000L
        private val CUE_COUNTS = Regex("(\\d{1,5})\\s*/\\s*(\\d{1,5})")

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(container) }
        }
    }
}
