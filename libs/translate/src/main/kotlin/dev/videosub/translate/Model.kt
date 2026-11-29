package dev.videosub.translate

/**
 * One subtitle line as the OCR stage produced it.
 *
 * @property index the line's stable identifier inside the video (cue id). [TranslationResult.failedIndexes]
 *   reports failures with these values, not with positions.
 * @property text the source text, exactly one cue's worth. Chinese cues often carry a whole sentence.
 * @property maxChars the width budget of the subtitle box, in characters including spaces, when the renderer
 *   knows it. The model is asked to stay under it and [LineBudget] enforces it on the way out.
 */
data class SubtitleLine(val index: Int, val text: String, val maxChars: Int? = null)

/**
 * One unit of translation work. [BatchingTranslator] splits big lists into several of these.
 *
 * @property sourceLanguage `"zh"`, `"en"`, or `"auto"`.
 * @property targetLanguage `"vi"` in production; any ISO code the prompt can name works.
 * @property contextLines source lines that precede this batch, for pronoun and tone continuity. They are
 *   context only: never translated, never returned. Ignored when [continuity] is non-empty, because the
 *   ledger's lines carry their Vietnamese already, which is strictly more information.
 * @property contextBrief what the context pass learned about the video: who the characters are and which
 *   Vietnamese pronouns each relationship keeps. Null when the pass did not run, which costs only quality,
 *   never correctness.
 * @property continuity the running memory of the batches already translated, rendered by
 *   [AddressLedger.continuityBlock]. [BatchingTranslator] fills this in itself when it runs sequentially;
 *   a caller building its own prompt sets it directly.
 * @property glossary source term to Vietnamese term. Passed to the model and folded into the cache key.
 */
data class TranslationRequest(
    val lines: List<SubtitleLine>,
    val sourceLanguage: String,
    val targetLanguage: String,
    val contextLines: List<String> = emptyList(),
    val glossary: Map<String, String> = emptyMap(),
    val contextBrief: ContextBrief? = null,
    val continuity: String = "",
)

/**
 * @property translations same order and same size as [TranslationRequest.lines]. A line that could not be
 *   translated holds the source text.
 * @property provider the [TranslationProvider.id] that produced the batch.
 * @property failedIndexes [SubtitleLine.index] values of lines that fell back to the source text.
 */
data class TranslationResult(
    val translations: List<String>,
    val provider: String,
    val failedIndexes: Set<Int> = emptySet(),
)

/**
 * A translation backend. Implementations translate exactly the lines they are given, in order, and never
 * change the number of lines; splitting work into batches is [BatchingTranslator]'s job.
 */
interface TranslationProvider {
    val id: String

    suspend fun translate(request: TranslationRequest): TranslationResult
}

/**
 * Implemented by providers that talk to one named model, so cache entries stay apart when the same
 * endpoint serves several models.
 */
interface ModelIdentifiedProvider {
    val modelId: String
}

/** Base type for everything this library throws at the caller. */
open class TranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The endpoint answered with a non-2xx status.
 *
 * @property statusCode HTTP status, so a caller can distinguish an auth problem (401/403) from throttling.
 */
class ProviderHttpException(
    val statusCode: Int,
    message: String,
    cause: Throwable? = null,
) : TranslationException(message, cause) {

    /** 429 and 5xx are worth another attempt; 4xx in general is not. */
    val retryable: Boolean get() = statusCode == 429 || statusCode in 500..599
}

/** The request ran out of time before the endpoint answered. */
class ProviderTimeoutException(message: String, cause: Throwable? = null) : TranslationException(message, cause)

/** The connection failed before a response arrived: DNS, refused, reset mid-flight. */
class ProviderNetworkException(message: String, cause: Throwable? = null) : TranslationException(message, cause)

/** The endpoint answered 2xx but the body was not a shape we can read. */
class ResponseParseException(message: String, cause: Throwable? = null) : TranslationException(message, cause)

/**
 * True when the same request can plausibly succeed later: throttling, a 5xx, a dropped connection, or a
 * timeout. Everything else (bad key, bad model name, malformed request) fails the same way every time.
 */
fun Throwable.isRetryable(): Boolean = when (this) {
    is ProviderHttpException -> retryable
    is ProviderTimeoutException -> true
    is ProviderNetworkException -> true
    is java.io.IOException -> true
    else -> false
}
