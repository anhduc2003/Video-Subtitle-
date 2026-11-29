package dev.videosub.vi.ocr

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
 * The download has to be visible, sized and stoppable before it exists as a feature. These tests drive
 * the real composable through its states with a fake manager: the size is on screen before anything is
 * fetched, "later" actually hides it, a running transfer can be stopped, and a failure says the app
 * still works.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi-rVN-w360dp-h800dp-480dpi", application = Application::class)
class OcrModelPromptTest {

    @get:Rule
    val compose = createComposeRule()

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

        compose.onNodeWithText(OcrModelCopy.title).assertIsDisplayed()
        compose.onNodeWithText(OcrModelCopy.offer("21,2 MB")).assertIsDisplayed()
        compose.onNodeWithText("Tải 21,2 MB").assertIsDisplayed()
        compose.onNodeWithText(OcrModelCopy.later).assertIsDisplayed()
        assertEquals(0, manager.installs)
    }

    @Test
    fun tappingDownloadStartsItOnce() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)

        compose.onNodeWithText("Tải 21,2 MB").performClick()

        assertEquals(1, manager.installs)
    }

    @Test
    fun laterHidesTheOfferWithoutDownloading() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)

        compose.onNodeWithText(OcrModelCopy.later).performClick()

        compose.onNodeWithText(OcrModelCopy.title).assertDoesNotExist()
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

        compose.onNodeWithText(OcrModelCopy.progress("4,0 MB", "21,2 MB", 18)).assertIsDisplayed()
        compose.onNodeWithText(OcrModelCopy.cancel).performClick()

        assertEquals(1, manager.cancels)
    }

    @Test
    fun anInterruptedTransferOffersOnlyTheRemainder() {
        val manager = FakeManager(
            OcrModelState.Interrupted(kept = 12_000_000, remaining = SIZE - 12_000_000),
            remainingBytes = SIZE - 12_000_000,
        )
        host(manager)

        compose.onNodeWithText(OcrModelCopy.resume("12,0 MB", "9,2 MB")).assertIsDisplayed()
        compose.onNodeWithText("Tải tiếp 9,2 MB").assertIsDisplayed()
    }

    @Test
    fun aFailureSaysTheBundledTierStillReads() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)
        compose.onNodeWithText("Tải 21,2 MB").performClick()

        manager.state.value = OcrModelState.Failed("HTTP 503", retryable = true)
        compose.waitForIdle()

        compose.onNodeWithText(OcrModelCopy.failed("HTTP 503")).assertIsDisplayed()
        compose.onNodeWithText(OcrModelCopy.bundledFallback).assertIsDisplayed()
        compose.onNodeWithText("Tải 21,2 MB").assertIsDisplayed()
    }

    @Test
    fun anInstalledModelConfirmsAndCloses() {
        val manager = FakeManager(OcrModelState.Available(SIZE))
        host(manager)
        compose.onNodeWithText("Tải 21,2 MB").performClick()

        manager.state.value = OcrModelState.Installed
        compose.waitForIdle()

        compose.onNodeWithText(OcrModelCopy.installed).assertIsDisplayed()
        compose.onNodeWithText(OcrModelCopy.close).performClick()
        compose.onNodeWithText(OcrModelCopy.title).assertDoesNotExist()
    }

    @Test
    fun aBuildWithoutAnInstallerShowsNothing() {
        val manager = FakeManager(OcrModelState.Unsupported)
        host(manager)

        compose.onNodeWithText(OcrModelCopy.title).assertDoesNotExist()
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
