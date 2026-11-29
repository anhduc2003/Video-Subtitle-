package dev.videosub.vi.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.LocalMotionEnabled
import dev.videosub.vi.ui.theme.VideoSubViTheme
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.videosub.vi.BuildConfig

/**
 * A layout audit for the same fixtures the screenshots use: every piece of text on every screen has
 * to sit inside the phone, and no two pieces may overlap. Long Vietnamese strings are the usual way a
 * screen breaks, and a screenshot cannot prove the absence of a clipped glyph — bounds can.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "vi-rVN-w360dp-h800dp-480dpi", application = Application::class)
class LayoutAuditTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun onlyOnDebug() {
        // The activity the Compose rule hosts comes from ui-test-manifest, which is debug-only, so
        // these tests run once — on the debug variant — instead of failing in the release one.
        Assume.assumeTrue(BuildConfig.APPLICATION_ID.endsWith(".debug"))
    }

    @Test
    fun darkScreensHaveNoClippedOrOverlappingText() = audit(dark = true)

    @Test
    fun lightScreensHaveNoClippedOrOverlappingText() = audit(dark = false)

    private fun audit(dark: Boolean) {
        val fixtures = ScreenshotTestFixtures.all()
        val index = mutableStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides false) {
                VideoSubViTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(LocalAppColors.current.background)) {
                        fixtures[index.value].content()
                    }
                }
            }
        }

        val problems = mutableListOf<String>()
        val seenLabels = mutableListOf<String>()
        val labelsByFixture = mutableMapOf<String, List<String>>()
        fixtures.forEachIndexed { position, fixture ->
            compose.activity.runOnUiThread { index.value = position }
            compose.waitForIdle()

            val root = compose.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            val viewport = compose.activity.window.decorView.let {
                Rect(0f, 0f, it.width.toFloat(), it.height.toFloat())
            }
            val labels = root.mapNotNull { node ->
                val texts = node.config.getOrNull(SemanticsProperties.Text) ?: return@mapNotNull null
                val joined = texts.joinToString(" ") { annotated -> annotated.text }
                if (joined.isBlank()) null else Label(joined, node.boundsInRoot, node)
            }

            seenLabels += labels.map { it.text }
            labelsByFixture[fixture.name] = labels.map { it.text }
            labels.forEach { label ->
                val text = label.text
                val bounds = label.bounds
                val node = label.node
                if (bounds.left < -1f || bounds.top < -1f ||
                    bounds.right > viewport.right + 1f || bounds.bottom > viewport.bottom + 1f
                ) {
                    problems += "${fixture.name}: \"$text\" escapes the screen ($bounds)"
                }
                if (bounds.width <= 0.5f || bounds.height <= 0.5f) {
                    problems += "${fixture.name}: \"$text\" has no area ($bounds)"
                }
                // Compose knows whether a text was laid out wider than its slot; ask it, instead of
                // trusting that an ellipsis was intended.
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)
                    ?.action
                    ?.invoke(layouts)
                layouts.forEach { layout ->
                    // The last line's visible end is where the glyphs stop: if it is short of the
                    // string, something was truncated, whatever the reason.
                    val shown = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
                    if (shown < text.length && text !in deliberatelyEllipsized) {
                        problems += "${fixture.name}: \"$text\" is cut short at $shown/${text.length} chars"
                    }
                }
            }

            if (fixture.overlaysContent) {
                println("audited ${fixture.name}: ${labels.size} text nodes (overlap skipped: sheet)")
                return@forEachIndexed
            }
            for (i in labels.indices) {
                for (j in i + 1 until labels.size) {
                    val textA = labels[i].text
                    val textB = labels[j].text
                    val a = labels[i].bounds
                    val b = labels[j].bounds
                    val overlap = intersect(a, b)
                    if (overlap > 4f && !contains(a, b) && !contains(b, a)) {
                        problems += "${fixture.name}: \"$textA\" overlaps \"$textB\" by ${overlap.toInt()}px²"
                    }
                }
            }
            println("audited ${fixture.name}: ${labels.size} text nodes")
        }

        assertTrue(
            problems.joinToString("\n").ifBlank { "clean" },
            problems.isEmpty(),
        )
        assertTrue(
            "The screens must render the Vietnamese strings, not the English values-en ones",
            seenLabels.any { it == "Chọn video" },
        )
        // Where the time went is the point of the stage pills: every stage has to reach the screen.
        val resultLabels = labelsByFixture["result"].orEmpty()
        listOf(
            "Xem trước 2.1s",
            "Tìm vùng 14.2s",
            "Nhận dạng 31.6s",
            "Dịch 18.4s",
            "Xuất 41.0s",
        ).forEach { pill ->
            assertTrue(
                "The result screen is missing the stage pill \"$pill\"",
                pill in resultLabels,
            )
        }
        // A fallback recogniser must be visible, and the cost of detection must be named before Start.
        assertTrue(
            "The result screen is missing the recogniser line",
            "Nhận dạng: PP-OCR (tiny)" in resultLabels,
        )
        assertTrue(
            "The review screen is missing the detection estimate",
            "Phân tích khoảng 2 phút cho video này" in labelsByFixture["review"].orEmpty(),
        )
    }

    private data class Label(
        val text: String,
        val bounds: Rect,
        val node: androidx.compose.ui.semantics.SemanticsNode,
    )

    /** File names are long on purpose and end in an ellipsis; everything else must fit. */
    private val deliberatelyEllipsized = setOf("Đêm ở Sài Gòn.mp4")

    private fun intersect(a: Rect, b: Rect): Float {
        val width = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
        val height = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        return width * height
    }

    private fun contains(outer: Rect, inner: Rect): Boolean =
        inner.left >= outer.left - 0.5f && inner.top >= outer.top - 0.5f &&
            inner.right <= outer.right + 0.5f && inner.bottom <= outer.bottom + 0.5f &&
            (outer.width > inner.width + 1f || outer.height > inner.height + 1f)
}
