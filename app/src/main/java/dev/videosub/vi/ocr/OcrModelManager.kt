package dev.videosub.vi.ocr

import kotlinx.coroutines.flow.StateFlow

/**
 * Where an install of the accurate recogniser stands, in the app's own words.
 *
 * The library has its own richer state type, but the app must build and run without that library, so
 * the screen depends on this and the library-backed implementation translates one into the other.
 */
sealed interface OcrModelState {

    /** No installer in this build: ML Kit and the bundled tier are all there is. */
    data object Unsupported : OcrModelState

    /** Nothing downloaded yet. A download would move [bytes] before it can start. */
    data class Available(val bytes: Long) : OcrModelState

    /**
     * An earlier attempt stopped part way and its bytes are still on disk: [remaining] is what a
     * retry has to move, [kept] is already there. Retrying resumes instead of starting over.
     */
    data class Interrupted(val kept: Long, val remaining: Long) : OcrModelState

    /** In flight: [downloaded] of [total] bytes, so a progress bar never guesses. */
    data class Downloading(val downloaded: Long, val total: Long) : OcrModelState

    /** Bytes are on disk; size and hash are being checked before the model replaces anything. */
    data object Verifying : OcrModelState

    /** The accurate tier is live. */
    data object Installed : OcrModelState

    /** Nothing was replaced; [retryable] is false when the same bytes would fail again. */
    data class Failed(val message: String, val retryable: Boolean) : OcrModelState

    /** The person stopped the download. The bundled tier keeps reading. */
    data object Cancelled : OcrModelState
}

/** Which tier the engine prefers, without a rebuild. Mirrors the library's `ModelPolicy`. */
enum class OcrModelPolicy { AUTO, FAST }

/**
 * The accurate-model download as the screen sees it.
 *
 * One explicit action starts it — [startInstall] — and nothing here touches the network on its own,
 * which is the difference between a feature and a background job the person never agreed to.
 */
interface OcrModelManager {

    val state: StateFlow<OcrModelState>

    /** True once the person said "later"; the next launch asks again. */
    val deferred: StateFlow<Boolean>

    val policy: OcrModelPolicy

    /** Bytes a first attempt moves. The number the offer shows before anything is fetched. */
    val requiredBytes: Long

    /** Bytes still to move right now: the full download, minus whatever a stopped attempt kept. */
    val remainingBytes: Long

    /** Fetch the accurate model, resuming a stopped attempt. A no-op while one is running. */
    fun startInstall()

    /** Stop the download; the bundled tier is untouched. */
    fun cancel()

    /** Hide the prompt for the rest of this launch. */
    fun defer()

    /** Throw away the bytes a stopped attempt kept, so the next one starts from zero. */
    fun discardPartial()

    /** Remove the downloaded model and fall back to the bundled tier. */
    fun uninstall()

    fun setPolicy(policy: OcrModelPolicy)
}
