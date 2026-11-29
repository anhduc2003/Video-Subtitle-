package dev.videosub.vi.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.videosub.vi.AppContainer
import dev.videosub.vi.R
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.PipelineStage
import dev.videosub.vi.pipeline.ProviderOption
import dev.videosub.vi.pipeline.StageTiming
import dev.videosub.vi.ui.components.CloudSettingsSheet
import dev.videosub.vi.ui.components.Toast
import dev.videosub.vi.ui.components.formatBytes
import dev.videosub.vi.ui.components.formatDuration
import dev.videosub.vi.ui.components.formatElapsed
import dev.videosub.vi.ui.components.formatStageTime
import dev.videosub.vi.ui.model.BandState
import dev.videosub.vi.ui.model.Choice
import dev.videosub.vi.ui.model.CrashNotice
import dev.videosub.vi.ui.model.FailureData
import dev.videosub.vi.ui.model.HomeData
import dev.videosub.vi.ui.model.ProcessingData
import dev.videosub.vi.ui.model.RecentItem
import dev.videosub.vi.ui.model.ResultData
import dev.videosub.vi.ui.model.ResultFailure
import dev.videosub.vi.ui.model.ReviewData
import dev.videosub.vi.ui.model.StageTimingRow
import dev.videosub.vi.ui.model.ReviewProblem as ProblemCard
import dev.videosub.vi.ui.model.ReviewProblemKind
import dev.videosub.vi.ui.screens.FailureScreen
import dev.videosub.vi.ui.screens.HomeScreen
import dev.videosub.vi.ui.screens.PreparingScreen
import dev.videosub.vi.ui.screens.ProcessScreen
import dev.videosub.vi.ui.screens.ResultScreen
import dev.videosub.vi.ui.screens.ReviewScreen
import dev.videosub.vi.ui.theme.LocalAppColors
import kotlinx.coroutines.delay

/**
 * The flow's host: one activity, four states, no navigation library. It owns the pieces that need an
 * Activity — the pickers — and translates the flow's state into the screens' plain data, so the
 * screens themselves stay renderable in a test with no view model at all.
 */
@Composable
fun VideoSubViApp(container: AppContainer) {
    val viewModel: AppViewModel = viewModel(factory = AppViewModel.factory(container))
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val recents by viewModel.recentVideos.collectAsStateWithLifecycle()
    val crash by viewModel.lastCrash.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val colors = LocalAppColors.current

    var toastText by remember { mutableStateOf<String?>(null) }
    var engineSettingsOpen by remember { mutableStateOf(false) }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.selectVideo(it.toString()) }
    }
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            viewModel.selectVideo(it.toString())
        }
    }
    val storagePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) viewModel.start() }

    val pickVideo: () -> Unit = {
        runCatching {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }.onFailure {
            openDocument.launch(arrayOf("video/*"))
        }
    }

    // Writing into the gallery needs a runtime permission only on API 26-28; newer versions go
    // through MediaStore without one.
    val startWithPermission: () -> Unit = {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            viewModel.start()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.notices.collect { notice ->
            toastText = when (notice) {
                UiNotice.SRT_SAVED -> context.getString(R.string.srt_saved)
                UiNotice.SRT_FAILED -> context.getString(R.string.srt_failed)
                UiNotice.SHARE_UNSUPPORTED -> context.getString(R.string.share_unsupported)
                UiNotice.CANCELLED -> context.getString(R.string.cancel_notice)
                UiNotice.SAVED -> context.getString(R.string.result_saved)
            }
            delay(2600)
            toastText = null
        }
    }

    BackHandler(
        enabled = screen is ScreenState.Review || screen is ScreenState.Result ||
            screen is ScreenState.ExportFailed || screen is ScreenState.Failed,
    ) { viewModel.reset() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            AnimatedContent(
                targetState = screen,
                // Key on the screen, not the whole state: the ticker rewrites elapsedMs every second
                // and progress rewrites percent, so keying the state would re-enter the screen on
                // every tick. A key change still slides and fades, as a screen change should.
                contentKey = { it::class },
                transitionSpec = {
                    (slideInHorizontally(animationSpec = tween(260)) { it / 14 } + fadeIn(tween(200)))
                        .togetherWith(
                            slideOutHorizontally(animationSpec = tween(200)) { -it / 20 } +
                                fadeOut(tween(150)),
                        )
                },
                label = "flow",
            ) { state ->
                when (state) {
                    is ScreenState.Picking -> HomeScreen(
                        data = homeData(container.providerOptions, settings, recents, crash?.summary),
                        onPick = pickVideo,
                        onOpenRecent = { item ->
                            recents.firstOrNull { it.video.publishedUri == item.id }
                                ?.let { viewModel.replay(it.video) }
                        },
                        onSettings = { engineSettingsOpen = true },
                        onShareCrashLog = { viewModel.shareCrashLog() },
                        onDismissCrashLog = { viewModel.dismissCrashLog() },
                    )

                    is ScreenState.Preparing -> PreparingScreen(videoName = state.name)

                    is ScreenState.Review -> ReviewScreen(
                        data = reviewData(state, settings, container.providerOptions),
                        onBack = viewModel::reset,
                        onBandChange = viewModel::updateBand,
                        onLanguageChange = { id -> viewModel.chooseScript(id.toScript()) },
                        onEngineChange = viewModel::chooseProvider,
                        onStart = startWithPermission,
                        onRetryDetection = viewModel::retryBandDetection,
                        onEngineSettings = { engineSettingsOpen = true },
                    )

                    is ScreenState.Processing -> ProcessScreen(
                        data = processingData(state),
                        onCancel = viewModel::cancel,
                    )

                    is ScreenState.Result -> ResultScreen(
                        data = ResultData(
                            videoName = state.result.published.displayName,
                            before = remember(state.before) { state.before?.asImageBitmap() },
                            after = remember(state.after) { state.after?.asImageBitmap() },
                            aspectRatio = state.result.info.aspectRatio,
                            size = formatBytes(state.result.published.sizeBytes),
                            duration = state.result.info.readableDuration,
                            cueCount = state.result.cues.size,
                            savedLabel = stringResource(R.string.result_saved),
                            // The pipeline writes the export into the gallery before the result screen,
                            // so the primary action opens it. A result that arrives unpublished keeps the
                            // "save" wording.
                            primaryLabel = stringResource(R.string.open_video),
                            cues = state.result.cues.mapIndexed { index, cue ->
                                dev.videosub.vi.ui.model.CueRow(
                                    index = index,
                                    time = formatDuration(cue.startMs),
                                    text = cue.displayText(),
                                )
                            },
                            selectedCue = state.selectedCue,
                            timings = stageTimingRows(state.result.timings),
                            ocrEngine = engineLabel(state.result.ocrEngine),
                        ),
                        onSelectCue = viewModel::selectCue,
                        onSave = viewModel::saveResult,
                        onShare = viewModel::shareResult,
                        onExportSrt = viewModel::exportSrt,
                        onRetry = viewModel::start,
                        onStartOver = viewModel::reset,
                    )

                    is ScreenState.ExportFailed -> ResultScreen(
                        data = ResultData(
                            videoName = state.info.displayName ?: "",
                            aspectRatio = state.info.aspectRatio,
                            size = formatBytes(state.info.sizeBytes),
                            duration = state.info.readableDuration,
                            cueCount = 0,
                            savedLabel = null,
                            failure = ResultFailure(
                                title = stringResource(R.string.export_failed_title),
                                message = state.message.ifBlank {
                                    stringResource(R.string.export_failed_body)
                                },
                                log = state.log,
                            ),
                        ),
                        onSave = {},
                        onShare = {},
                        onExportSrt = {},
                        onRetry = viewModel::start,
                        onStartOver = viewModel::reset,
                    )

                    is ScreenState.Failed -> FailureScreen(
                        data = failureData(state.failure),
                        onPrimary = {
                            viewModel.reset()
                            pickVideo()
                        },
                        onSecondary = viewModel::reset,
                    )
                }
            }
        }

        Toast(
            text = toastText,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 18.dp,
                ),
        )
    }

    CloudSettingsSheet(
        visible = engineSettingsOpen,
        settings = settings,
        onSave = { baseUrl, model, key ->
            viewModel.saveCloudSettings(baseUrl, model, key)
            engineSettingsOpen = false
        },
        onClearKey = viewModel::clearApiKey,
        onDismiss = { engineSettingsOpen = false },
    )
}

// ---- state -> screen data -------------------------------------------------------------------

@Composable
private fun homeData(
    providers: List<ProviderOption>,
    settings: AppSettings,
    recents: List<RecentThumb>,
    crashSummary: String?,
): HomeData {
    val current = providers.firstOrNull { it.id == settings.providerId }
    return HomeData(
        recents = recents.take(3).map { thumb ->
            RecentItem(
                id = thumb.video.publishedUri,
                title = thumb.video.displayName,
                duration = formatDuration(thumb.video.durationMs),
                detail = stringResource(
                    R.string.recent_detail,
                    thumb.video.cueCount,
                    formatBytes(thumb.video.sizeBytes),
                ),
                thumbnail = remember(thumb.thumbnail) { thumb.thumbnail?.asImageBitmap() },
            )
        },
        privacyNote = stringResource(
            if (current?.isOffline == true) R.string.home_privacy_offline else R.string.home_privacy_online,
        ),
        crash = crashSummary?.let { CrashNotice(it) },
    )
}

@Composable
private fun reviewData(
    state: ScreenState.Review,
    settings: AppSettings,
    providers: List<ProviderOption>,
): ReviewData {
    val band = state.band
    val bandState = when {
        state.detecting -> BandState.DETECTING
        band == null -> BandState.MISSING
        // The detector found the band by itself or it did not; "did not" is a warning the person has
        // to act on, not a neutral "you placed this".
        state.autoBandFailed -> BandState.MISSING
        else -> BandState.DETECTED
    }
    val current = providers.firstOrNull { it.id == settings.providerId }
    val engine = Choice(
        id = settings.providerId,
        label = stringResource(engineLabelRes(current?.labelKey ?: "")),
        hint = stringResource(engineHintRes(current?.labelKey ?: "")),
        badge = when {
            current?.isOffline == true -> stringResource(R.string.engine_badge_offline)
            current?.requiresApiKey == true && !settings.hasApiKey ->
                stringResource(R.string.engine_badge_key)
            else -> null
        },
        needsSetup = current?.requiresBaseUrl == true,
    )
    return ReviewData(
        videoName = state.info.displayName ?: "",
        duration = state.info.readableDuration,
        resolution = "${state.info.width}\u00d7${state.info.height}",
        size = formatBytes(state.info.sizeBytes),
        aspectRatio = state.info.aspectRatio,
        preview = remember(state.preview) { state.preview?.asImageBitmap() },
        bandLeft = band?.left ?: 0.02f,
        bandTop = band?.top ?: 0.58f,
        bandRight = band?.right ?: 0.98f,
        bandBottom = band?.bottom ?: 0.98f,
        bandState = bandState,
        languages = languageChoices(),
        selectedLanguageId = state.script.name.lowercase(),
        engine = engine,
        engines = providers.map { option ->
            Choice(
                id = option.id,
                label = stringResource(engineLabelRes(option.labelKey)),
                hint = stringResource(engineHintRes(option.labelKey)),
                badge = if (option.isOffline) stringResource(R.string.engine_badge_offline) else null,
                needsSetup = option.requiresBaseUrl,
            )
        },
        problem = reviewProblem(state.problem),
        estimate = estimateText(state.info.durationMs),
        coverage = state.coverage?.let { coverage ->
            stringResource(
                R.string.coverage_found,
                coverage.captionRuns,
                formatDuration(coverage.firstMs),
                formatDuration(coverage.lastMs),
            )
        },
        canStart = band != null && !state.detecting,
        detectionEstimate = detectionEstimateText(state.info.durationMs),
    )
}

@Composable
private fun processingData(state: ScreenState.Processing): ProcessingData {
    val minutesLeft = ((100 - state.percent) / 100f * state.info.durationMs * 0.6f / 60_000f).toInt()
    return ProcessingData(
        videoName = state.info.displayName ?: "",
        percent = state.percent,
        stageTitle = stringResource(stageLabel(state.stage)),
        stageIndex = state.stage.ordinal,
        steps = listOf(
            stringResource(R.string.step_analyzing),
            stringResource(R.string.step_reading),
            stringResource(R.string.step_translating),
            stringResource(R.string.step_rendering),
        ),
        cueRead = state.cueRead,
        cueTotal = state.cueTotal,
        elapsed = formatElapsed(state.elapsedMs),
        remaining = if (minutesLeft >= 1) {
            stringResource(
                R.string.processing_remaining,
                stringResource(R.string.estimate_minutes, minutesLeft),
            )
        } else {
            null
        },
    )
}

@Composable
private fun failureData(failure: LoadFailure): FailureData = when (failure) {
    LoadFailure.NO_ACCESS -> FailureData(
        title = stringResource(R.string.error_no_access),
        message = stringResource(R.string.error_no_access_body),
        primaryLabel = stringResource(R.string.pick_again),
    )
    else -> FailureData(
        title = stringResource(R.string.error_title),
        message = stringResource(
            when (failure) {
                LoadFailure.UNREADABLE -> R.string.error_unreadable
                LoadFailure.NO_VIDEO_TRACK -> R.string.error_no_video_track
                LoadFailure.UNSUPPORTED_CODEC -> R.string.error_unsupported_codec
                LoadFailure.EMPTY -> R.string.error_empty
                else -> R.string.error_generic
            },
        ),
        primaryLabel = stringResource(R.string.change_video),
    )
}

@Composable
private fun languageChoices(): List<Choice> = listOf(
    OcrScript.AUTO to R.string.lang_auto,
    OcrScript.CHINESE to R.string.lang_chinese,
    OcrScript.JAPANESE to R.string.lang_japanese,
    OcrScript.KOREAN to R.string.lang_korean,
    OcrScript.LATIN to R.string.lang_english,
).map { (script, label) ->
    Choice(
        id = script.name.lowercase(),
        label = stringResource(label),
        hint = stringResource(
            when (script) {
                OcrScript.AUTO -> R.string.lang_auto_hint
                OcrScript.CHINESE -> R.string.lang_chinese_hint
                OcrScript.JAPANESE -> R.string.lang_japanese_hint
                OcrScript.KOREAN -> R.string.lang_korean_hint
                else -> R.string.lang_english_hint
            },
        ),
    )
}

/**
 * What the detection pass alone will cost. It samples at 4 fps and spends about 20 ms on each sampled
 * frame, so the cost is duration x 4 x 0.02; rounded up to five seconds, because an estimate that
 * lands early reads as a lie. VIDE-3 keeps the sampler aligned with this constant.
 */
/**
 * What detection alone will cost. The sampler runs at 4 fps and a mid-range phone spends about 40 ms
 * on each sampled frame — decode, scale to 480 px, then the tracker — so the cost is duration x 4 x 0.04,
 * rounded up to five seconds. Whole minutes round up too: 110 seconds reads as two minutes, not one.
 * VIDE-3 keeps the sampler aligned with this constant and corrects it from the first real log line.
 */
@Composable
private fun detectionEstimateText(durationMs: Long): String? {
    if (durationMs <= 0L) return null
    val seconds = ((durationMs / 250.0 * 0.04 + 4.9) / 5).toLong() * 5
    return if (seconds < 90) {
        stringResource(
            R.string.review_detect_estimate,
            stringResource(R.string.estimate_seconds, seconds),
        )
    } else {
        stringResource(
            R.string.review_detect_estimate,
            stringResource(R.string.estimate_minutes, ((seconds + 59) / 60).toInt()),
        )
    }
}

@Composable
private fun estimateText(durationMs: Long): String {
    val minutes = (durationMs * 0.6f / 60_000f).toInt()
    return if (minutes < 1) {
        stringResource(R.string.review_estimate, stringResource(R.string.estimate_soon))
    } else {
        stringResource(
            R.string.review_estimate,
            stringResource(R.string.estimate_minutes, minutes),
        )
    }
}

@Composable
private fun reviewProblem(problem: ReviewProblem?): ProblemCard? = when (problem) {
    ReviewProblem.API_KEY_MISSING -> ProblemCard(
        ReviewProblemKind.API_KEY,
        stringResource(R.string.problem_api_key_title),
        stringResource(R.string.problem_api_key_body),
    )
    ReviewProblem.NO_SUBTITLES -> ProblemCard(
        ReviewProblemKind.NO_SUBTITLES,
        stringResource(R.string.problem_no_subtitles_title),
        stringResource(R.string.problem_no_subtitles_body),
    )
    ReviewProblem.TRANSLATION_FAILED -> ProblemCard(
        ReviewProblemKind.TRANSLATION,
        stringResource(R.string.problem_translate_title),
        stringResource(R.string.problem_translate_body),
    )
    ReviewProblem.RENDER_FAILED -> ProblemCard(
        ReviewProblemKind.RENDER,
        stringResource(R.string.problem_render_title),
        stringResource(R.string.problem_render_body),
    )
    ReviewProblem.NO_ACCESS -> ProblemCard(
        ReviewProblemKind.GENERIC,
        stringResource(R.string.error_no_access),
        stringResource(R.string.error_no_access_body),
    )
    ReviewProblem.GENERIC -> ProblemCard(
        ReviewProblemKind.GENERIC,
        stringResource(R.string.problem_generic_title),
        stringResource(R.string.problem_generic_body),
    )
    null -> null
}

private fun stageLabel(stage: PipelineStage): Int = when (stage) {
    PipelineStage.ANALYZING -> R.string.stage_analyzing
    PipelineStage.READING_SUBTITLES -> R.string.stage_reading
    PipelineStage.TRANSLATING -> R.string.stage_translating
    PipelineStage.RENDERING -> R.string.stage_rendering
}

private fun engineLabelRes(labelKey: String): Int = when (labelKey) {
    "mlkit_on_device" -> R.string.engine_on_device
    "kiro_gateway" -> R.string.engine_kiro
    else -> R.string.engine_cloud
}

private fun engineHintRes(labelKey: String): Int = when (labelKey) {
    "mlkit_on_device" -> R.string.engine_on_device_hint
    "kiro_gateway" -> R.string.engine_kiro_hint
    else -> R.string.engine_cloud_hint
}

private fun String.toScript(): OcrScript =
    OcrScript.entries.firstOrNull { it.name.equals(this, ignoreCase = true) } ?: OcrScript.AUTO

/**
 * One pill per pipeline stage, labelled in Vietnamese. The pipeline reports plain labels; the strings
 * and the duration format are the screen's business, so no pipeline type reaches the screen.
 */
/**
 * The recogniser's id in the person's words. An engine this build does not know keeps its raw id, so a
 * new backend is visible rather than blank.
 */
@Composable
private fun engineLabel(id: String): String? = when (id) {
    "" -> null
    "pp-ocr-v6-tiny" -> stringResource(R.string.engine_pp_ocr_tiny)
    "pp-ocr-v6-small" -> stringResource(R.string.engine_pp_ocr_small)
    "mlkit" -> stringResource(R.string.engine_mlkit)
    else -> id
}

@Composable
private fun stageTimingRows(timings: List<StageTiming>): List<StageTimingRow> = timings.map { timing ->
    StageTimingRow(
        label = when (timing.label) {
            "probe" -> stringResource(R.string.stage_probe)
            "preview" -> stringResource(R.string.stage_preview)
            "detect" -> stringResource(R.string.stage_detect)
            "ocr" -> stringResource(R.string.stage_ocr)
            "translate" -> stringResource(R.string.stage_translate)
            "render" -> stringResource(R.string.stage_render)
            else -> timing.label
        },
        value = formatStageTime(timing.elapsedMs),
    )
}
