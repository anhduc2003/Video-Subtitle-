package dev.videosub.vi.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.LocalMotionEnabled
import dev.videosub.vi.ui.theme.VideoSubViTheme
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.videosub.vi.BuildConfig
import java.io.File
import java.io.FileOutputStream

/**
 * Every screen state, rendered on the JVM to a PNG at 1080x2400.
 *
 * No emulator and no phone: Robolectric provides the Android runtime and native graphics, the
 * activity hosts the real Compose tree, and this writes what the decor view drew. The screenshots in
 * the pull request are these files — not a mock-up.
 *
 * `./gradlew :app:testDebugUnitTest --tests dev.videosub.vi.ui.ScreenshotTest` writes
 * `app/build/renders/VIDE-6/<screen>-<theme>.png`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "vi-rVN-w360dp-h800dp-480dpi", application = Application::class)
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun onlyOnDebug() {
        // The activity the Compose rule hosts comes from ui-test-manifest, which is debug-only, so
        // these tests run once — on the debug variant — instead of failing in the release one.
        Assume.assumeTrue(BuildConfig.APPLICATION_ID.endsWith(".debug"))
    }

    @Test
    fun darkTheme() = renderAll(dark = true)

    @Test
    fun lightTheme() = renderAll(dark = false)

    private fun renderAll(dark: Boolean) {
        val fixtures = ScreenshotTestFixtures.all()
        val index = mutableStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalMotionEnabled provides false) {
                VideoSubViTheme(darkTheme = dark) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(LocalAppColors.current.background),
                    ) {
                        fixtures[index.value].content()
                    }
                }
            }
        }

        fixtures.forEachIndexed { position, fixture ->
            compose.activity.runOnUiThread { index.value = position }
            compose.waitForIdle()
            capture("${fixture.name}-${if (dark) "dark" else "light"}")
        }
    }

    private fun capture(name: String) {
        val view = compose.activity.window.decorView
        check(view.width > 0 && view.height > 0) { "The decor view never got laid out" }
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val directory = File(System.getProperty("renders.dir") ?: "build/renders/VIDE-6")
        directory.mkdirs()
        FileOutputStream(File(directory, "$name.png")).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        println("wrote $name.png ${bitmap.width}x${bitmap.height}")
    }
}
