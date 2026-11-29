package dev.videosub.vi.ocr

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.videosub.vi.R
import dev.videosub.vi.ui.theme.VideoSubViTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The download has to be sized and stoppable before it exists as a feature. These tests drive the
 * real composable through its states with a fake manager: the size is on screen before anything is
 * fetched, "Để sau" actually hides it, a running transfer can be stopped, and a failure says the app
 * still works. The copy comes from `res/values`, so the assertions read the same strings the app does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi-rVN-w360dp-h800dp-480dpi", application = Application::class)
class OcrModelPromptTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private class FakeManager(
        state: OcrModelState,
        override val requiredBytes: Long = SIZE,
        override val remainingBytes: Long = SIZE,
    ) : OcrModelManager {
        override val state = MutableStateFlow(state)
        override val deferred = MutableStateFlow(false)
        override val policy: OcrModelPolicy = OcrModelPolicy.AUTO
        var installs = 0
        var cancels = 0
        var defers = 0

        override fun startInstall() {
            installs++
        }

        override fun cancel() {
            cancels++
        }

        override fun defer() {
            defers++
            deferred.value = true
        }

        override fun discardPartial() = Unit
        override fun uninstall() = Unit
        override fun setPolicy(policy: OcrModelPolicy) = Unit
    }

    private fun host(manager: OcrModelManager) {
        compose.setContent {
            VideoSubViTheme {
                OcrModelPromptHost(manager)
            }
        }
    }

    @Test
    fun theOfferNamesTheSizeBeforeAnythingIsFetched() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)

        compose.onNodeWithText(string(R.string.ocr_model_title)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.ocr_model_offer, "21,2 MB")).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.ocr_model_download, "21,2 MB")).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.ocr_model_later)).assertIsDisplayed()
        assertEquals(0, manager.installs)
    }

    @Test
    fun tappingDownloadStartsItOnce() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)

        compose.onNodeWithText(string(R.string.ocr_model_download, "21,2 MB")).performClick()

        assertEquals(1, manager.installs)
    }

    @Test
    fun laterHidesTheOffer() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)

        compose.onNodeWithText(string(R.string.ocr_model_later)).performClick()

        compose.onNodeWithText(string(R.string.ocr_model_title)).assertDoesNotExist()
        assertEquals(1, manager.defers)
        assertEquals(0, manager.installs)
    }

    @Test
    fun aRunningTransferShowsBytesAndCanBeStopped() {
        val manager = FakeManager(
            OcrModelState.Downloading(downloaded = 4_000_000, total = SIZE),
            remainingBytes = SIZE - 4_000_000,
        )
        host(manager)

        compose.onNodeWithText(string(R.string.ocr_model_progress, "4,0 MB", "21,2 MB", 18))
            .assertIsDisplayed()
        compose.onNodeWithText(string(R.string.cancel)).performClick()

        assertEquals(1, manager.cancels)
    }

    @Test
    fun aRunningTransferCannotBeDismissedByItsCloseButton() {
        val manager = FakeManager(
            OcrModelState.Downloading(downloaded = 4_000_000, total = SIZE),
            remainingBytes = SIZE - 4_000_000,
        )
        host(manager)

        // No close affordance while bytes are moving: the transfer's own button is the only way out.
        compose.onNodeWithText(string(R.string.ocr_model_later)).assertDoesNotExist()
        assertEquals(0, manager.defers)
    }

    @Test
    fun anInterruptedTransferOnlyAsksForTheRemainder() {
        val manager = FakeManager(
            OcrModelState.Interrupted(kept = 12_000_000, remaining = SIZE - 12_000_000),
            remainingBytes = SIZE - 12_000_000,
        )
        host(manager)

        compose.onNodeWithText(string(R.string.ocr_model_resume, "12,0 MB", "9,2 MB"))
            .assertIsDisplayed()
        compose.onNodeWithText(string(R.string.ocr_model_download_resume, "9,2 MB")).assertIsDisplayed()
    }

    @Test
    fun aFailureSaysTheBundledTierStillReads() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)
        compose.onNodeWithText(string(R.string.ocr_model_download, "21,2 MB")).performClick()

        manager.state.value = OcrModelState.Failed("HTTP 503", retryable = true)
        compose.waitForIdle()

        compose.onNodeWithText(string(R.string.ocr_model_failed, "HTTP 503")).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.ocr_model_bundled_fallback)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.ocr_model_download, "21,2 MB")).assertIsDisplayed()
    }

    @Test
    fun anInstalledModelConfirmsAndCloses() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)
        compose.onNodeWithText(string(R.string.ocr_model_download, "21,2 MB")).performClick()

        manager.state.value = OcrModelState.Installed
        compose.waitForIdle()

        compose.onNodeWithText(string(R.string.ocr_model_installed)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.close)).performClick()
        compose.onNodeWithText(string(R.string.ocr_model_title)).assertDoesNotExist()
    }

    @Test
    fun aBuildWithoutAnInstallerShowsNothing() {
        val manager = FakeManager(OcrModelState.Unsupported)
        host(manager)

        compose.onNodeWithText(string(R.string.ocr_model_title)).assertDoesNotExist()
    }

    @Test
    fun sizesReadAsDecimalMegabytes() {
        assertEquals("21,2 MB", formatModelBytes(SIZE))
        assertEquals("0 MB", formatModelBytes(0))
        assertEquals("9,2 MB", formatModelBytes(9_200_000))
        assertTrue(formatModelBytes(512).endsWith("MB"))
    }

    private companion object {
        const val SIZE = 21_234_383L
    }
}
