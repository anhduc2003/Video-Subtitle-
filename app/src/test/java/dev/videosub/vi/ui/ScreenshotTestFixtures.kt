package dev.videosub.vi.ui

import androidx.compose.runtime.Composable
import dev.videosub.vi.ocr.OcrModelManager
import dev.videosub.vi.ocr.OcrModelPolicy
import dev.videosub.vi.ocr.OcrModelPromptHost
import dev.videosub.vi.ocr.OcrModelState
import dev.videosub.vi.ui.model.BandState
import dev.videosub.vi.ui.model.Choice
import dev.videosub.vi.ui.model.CrashNotice
import dev.videosub.vi.ui.model.CueRow
import dev.videosub.vi.ui.model.FailureData
import dev.videosub.vi.ui.model.HomeData
import dev.videosub.vi.ui.model.ProcessingData
import dev.videosub.vi.ui.model.RecentItem
import dev.videosub.vi.ui.model.ResultData
import dev.videosub.vi.ui.model.ResultFailure
import dev.videosub.vi.ui.model.ReviewData
import dev.videosub.vi.ui.model.StageTimingRow
import dev.videosub.vi.ui.screens.FailureScreen
import dev.videosub.vi.ui.screens.HomeScreen
import dev.videosub.vi.ui.screens.ProcessScreen
import dev.videosub.vi.ui.screens.ResultScreen
import dev.videosub.vi.ui.screens.ReviewScreen
import dev.videosub.vi.ui.screens.ReviewSheet
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The states the screenshots and the layout audit share. The copy here is what a person sees — the
 * real Vietnamese strings, at the length they really are — because a fixture with "Lorem ipsum" hides
 * exactly the bugs a screenshot is supposed to catch.
 */
object ScreenshotTestFixtures {

class Fixture(
    val name: String,
    /** True when the screen shows a sheet on top of content: overlaying text is the intent there. */
    val overlaysContent: Boolean = false,
    val content: @Composable () -> Unit,
)

fun all(): List<Fixture> = listOf(
    Fixture("home-empty") {
        HomeScreen(
            data = HomeData(
                recents = emptyList(),
                privacyNote = "Chạy hoàn toàn trên máy, không gửi gì lên mạng.",
            ),
            onPick = {},
            onOpenRecent = {},
            onSettings = {},
        )
    },
    Fixture("home-recents") {
        HomeScreen(
            data = HomeData(
                recents = listOf(
                    RecentItem("1", "Đà Lạt mùa mưa.mp4", "11:07", "424 câu · 118 MB", TestFrames.thumb(0)),
                    RecentItem("2", "Phỏng vấn tập 3.mp4", "24:31", "918 câu · 402 MB", TestFrames.thumb(1)),
                    RecentItem("3", "Vlog cuối tuần.mp4", "06:12", "211 câu · 64 MB", TestFrames.thumb(2)),
                ),
                privacyNote = "Video xử lý trên máy; chỉ phần chữ được gửi tới nguồn dịch bạn chọn.",
            ),
            onPick = {},
            onOpenRecent = {},
            onSettings = {},
        )
    },
    Fixture("home-recovered") {
        HomeScreen(
            data = HomeData(
                recents = listOf(
                    RecentItem("1", "Đà Lạt mùa mưa.mp4", "11:07", "424 câu · 118 MB", TestFrames.thumb(0)),
                ),
                privacyNote = "Chạy hoàn toàn trên máy, không gửi gì lên mạng.",
                crash = CrashNotice("Dừng ở bước ghép video — lần chạy 07:41, log đã lưu trên máy."),
            ),
            onPick = {},
            onOpenRecent = {},
            onSettings = {},
        )
    },
    Fixture("review") {
        ReviewScreen(
            data = reviewData(),
            onBack = {},
            onBandChange = {},
            onLanguageChange = {},
            onEngineChange = {},
            onStart = {},
            onRetryDetection = {},
        )
    },
    Fixture("review-no-subtitles") {
        ReviewScreen(
            data = reviewData().copy(
                bandState = BandState.MISSING,
                coverage = null,
            ),
            onBack = {},
            onBandChange = {},
            onLanguageChange = {},
            onEngineChange = {},
            onStart = {},
            onRetryDetection = {},
        )
    },
    Fixture("review-sheet", overlaysContent = true) {
        ReviewScreen(
            data = reviewData(),
            onBack = {},
            onBandChange = {},
            onLanguageChange = {},
            onEngineChange = {},
            onStart = {},
            onRetryDetection = {},
            startSheet = ReviewSheet.ENGINE,
        )
    },
    Fixture("review-problem") {
        ReviewScreen(
            data = reviewData().copy(
                problem = dev.videosub.vi.ui.model.ReviewProblem(
                    dev.videosub.vi.ui.model.ReviewProblemKind.API_KEY,
                    "Chưa có API key",
                    "Nguồn dịch bạn chọn cần khoá. Mở nguồn dịch để dán khoá, hoặc chuyển sang dịch trên máy.",
                ),
            ),
            onBack = {},
            onBandChange = {},
            onLanguageChange = {},
            onEngineChange = {},
            onStart = {},
            onRetryDetection = {},
        )
    },
    Fixture("processing") {
        ProcessScreen(data = processingData(), onCancel = {})
    },
    Fixture("result") {
        ResultScreen(
            data = resultData(),
            onSave = {},
            onShare = {},
            onExportSrt = {},
            onRetry = {},
            onStartOver = {},
        )
    },
    Fixture("result-error") {
        ResultScreen(
            data = failureResult(),
            onSave = {},
            onShare = {},
            onExportSrt = {},
            onRetry = {},
            onStartOver = {},
        )
    },
    Fixture("result-error-log", overlaysContent = true) {
        ResultScreen(
            data = failureResult(),
            onSave = {},
            onShare = {},
            onExportSrt = {},
            onRetry = {},
            onStartOver = {},
            showLog = true,
        )
    },
    Fixture("ocr-model-prompt", overlaysContent = true) {
        OcrModelPromptHost(promptOfferManager)
    },
    Fixture("ocr-model-downloading", overlaysContent = true) {
        OcrModelPromptHost(promptDownloadManager)
    },
    Fixture("permission") {
        FailureScreen(
            data = FailureData(
                title = "Chưa được phép đọc tệp",
                message = "App chỉ đọc đúng tệp bạn chọn. Bấm Chọn lại rồi chọn video một lần nữa.",
                primaryLabel = "Chọn lại",
            ),
            onPrimary = {},
            onSecondary = {},
        )
    },
)

private const val PROMPT_BYTES = 21_234_383L

/** Held at file scope so a recomposition keeps the same flow instead of restarting the collection. */
private val promptOfferManager = PromptPreviewManager(OcrModelState.Available(PROMPT_BYTES))

private val promptDownloadManager = PromptPreviewManager(
    OcrModelState.Downloading(downloaded = 8_400_000L, total = PROMPT_BYTES),
    remainingBytes = PROMPT_BYTES - 8_400_000L,
)

/** A manager frozen in one state, so the prompt's screenshots are a still frame of that state. */
private class PromptPreviewManager(
    state: OcrModelState,
    override val remainingBytes: Long = PROMPT_BYTES,
) : OcrModelManager {
    override val state = MutableStateFlow(state)
    override val deferred = MutableStateFlow(false)
    override val policy = OcrModelPolicy.AUTO
    override val requiredBytes = PROMPT_BYTES
    override fun startInstall() = Unit
    override fun cancel() = Unit
    override fun defer() = Unit
    override fun discardPartial() = Unit
    override fun uninstall() = Unit
    override fun setPolicy(policy: OcrModelPolicy) = Unit
}

private fun reviewData() = ReviewData(
    videoName = "Đêm ở Sài Gòn.mp4",
    duration = "11:07",
    resolution = "1280×720",
    size = "205 MB",
    aspectRatio = 16f / 9f,
    preview = TestFrames.still("When the sun goes down, the city starts to breathe."),
    bandLeft = 0.06f,
    bandTop = 0.775f,
    bandRight = 0.945f,
    bandBottom = 0.93f,
    bandState = BandState.DETECTED,
    languages = listOf(
        Choice("auto", "Tự động", "Tự nhận ra chữ Trung, Nhật, Hàn hay Latinh."),
        Choice("chinese", "Trung", "Giản thể hoặc phồn thể."),
        Choice("japanese", "Nhật", "Kanji, hiragana và katakana."),
        Choice("korean", "Hàn", "Hangul."),
        Choice("latin", "Anh", "Tiếng Anh và các thứ tiếng dùng chữ Latinh."),
    ),
    selectedLanguageId = "auto",
    engine = Choice(
        id = "openai-compatible",
        label = "API online",
        hint = "DeepSeek, Gemini, OpenAI hoặc gateway tương thích.",
        badge = "cần khoá",
        needsSetup = true,
    ),
    engines = listOf(
        Choice("mlkit-on-device", "Trên máy", "Dịch ngay trên điện thoại, không cần mạng.", "không cần mạng"),
        Choice(
            "openai-compatible",
            "API online",
            "DeepSeek, Gemini, OpenAI hoặc gateway tương thích.",
            null,
            needsSetup = true,
        ),
        Choice(
            "kiro-gateway",
            "Kiro gateway",
            "Qua kRouter trên máy tính, cùng mạng Wi-Fi.",
            null,
            needsSetup = true,
        ),
    ),
    estimate = "Khoảng 6 phút cho video này",
    coverage = "Thấy phụ đề trong 46 đoạn · 0:15 – 10:58",
    detectionEstimate = "Phân tích khoảng 2 phút cho video này",
    canStart = true,
)

private fun processingData() = ProcessingData(
    videoName = "Đêm ở Sài Gòn.mp4",
    percent = 42,
    stageTitle = "Đang đọc chữ",
    stageIndex = 1,
    steps = listOf(
        "Tìm vùng phụ đề",
        "Đọc chữ",
        "Dịch sang tiếng Việt",
        "Ghép video",
    ),
    cueRead = 142,
    cueTotal = 496,
    elapsed = "0:47",
    remaining = "còn khoảng 4 phút",
)

private fun resultData() = ResultData(
    videoName = "Đêm ở Sài Gòn.mp4",
    before = TestFrames.still("When the sun goes down, the city starts to breathe."),
    after = TestFrames.still(translatedLine = "Khi mặt trời lặn, thành phố bắt đầu thở."),
    aspectRatio = 16f / 9f,
    size = "118 MB",
    duration = "11:07",
    cueCount = 424,
    savedLabel = "Đã lưu vào Thư viện",
    primaryLabel = "Mở video",
    selectedCue = 2,
    timings = listOf(
        StageTimingRow("Xem trước", "2.1s"),
        StageTimingRow("Tìm vùng", "14.2s"),
        StageTimingRow("Nhận dạng", "31.6s"),
        StageTimingRow("Dịch", "18.4s"),
        StageTimingRow("Xuất", "41.0s"),
    ),
    ocrEngine = "PP-OCR (tiny)",
    cues = listOf(
        CueRow(0, "0:14", "Khi mặt trời lặn, thành phố bắt đầu thở."),
        CueRow(1, "0:19", "Mình đứng ở đây đã ba tiếng rồi."),
        CueRow(2, "0:24", "Mọi người thường hỏi mình quay bằng gì."),
        CueRow(3, "0:31", "Chỉ là một chiếc điện thoại cũ thôi."),
        CueRow(4, "0:36", "Nhưng ánh sáng lúc này thì không mua được."),
        CueRow(5, "0:42", "Bạn cứ đợi thêm mười phút nữa nhé."),
        CueRow(6, "0:51", "Đêm nay chắc sẽ có sương."),
    ),
)

private fun failureResult() = ResultData(
    videoName = "Đêm ở Sài Gòn.mp4",
    aspectRatio = 16f / 9f,
    size = "205 MB",
    duration = "11:07",
    cueCount = 0,
    savedLabel = null,
    failure = ResultFailure(
        title = "Xuất video thất bại",
        message = "Bước ghép hình dừng giữa chừng. Thử lại thường là đủ — nếu không, chọn video khác.",
        log = """
            PipelineException: encoder stopped responding (stage RENDERING)
            stage: RENDERING
            cue count: 424, mask: SOLID, output: 1280x720@30

            07:41:02.118 [render] create Transformer
            07:41:02.402 [render] overlay attached, 424 cues
            07:41:19.880 [render] progress 0.42
            07:41:20.011 [pipeline] stage RENDERING failed: IllegalStateException
        """.trimIndent(),
    ),
)

}
