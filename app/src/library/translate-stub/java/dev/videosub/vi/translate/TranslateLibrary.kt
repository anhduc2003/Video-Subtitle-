package dev.videosub.vi.translate

import dev.videosub.vi.pipeline.TranslationProvider

/**
 * `libs/translate` is not part of this build, so the app keeps its own OpenAI-compatible provider.
 * The library's branch replaces this file's sibling (`app/src/library/translate`) as soon as the
 * directory exists — that is the whole swap.
 */
object TranslateLibrary {

    fun providerOrNull(
        config: CloudProviderConfig,
        transport: HttpTransport,
        id: String = OpenAiCompatibleProvider.ID,
    ): TranslationProvider? = null
}
