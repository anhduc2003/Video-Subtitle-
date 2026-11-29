package dev.videosub.vi.translate

import android.content.Context
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import dev.videosub.vi.pipeline.TranslationBatcher
import dev.videosub.vi.pipeline.TranslationProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * ML Kit on-device translation: free, and fully offline once the language models have been
 * downloaded. The source language is auto-detected per batch with ML Kit's language identifier, so a
 * video does not need to be tagged with its language up front.
 */
class MlKitOnDeviceProvider(private val context: Context) : TranslationProvider {

    override val id: String = ID
    override val displayName: String = "On-device (ML Kit)"

    private val translators = ConcurrentHashMap<String, Translator>()
    private val languageIdentifier by lazy { LanguageIdentification.getClient() }

    override suspend fun isAvailable(): Boolean = true

    override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) {
        onProgress(0f)
        val target = mlKitLanguage(targetLanguage)
        // Warm the most likely pair so the first cue does not pay for the model download.
        val translator = translatorFor(TranslateLanguage.ENGLISH, target)
        download(translator)
        runCatching { translateLine(translator, "Hello") }
        onProgress(1f)
    }

    override suspend fun translate(lines: List<String>, targetLanguage: String): List<String> {
        if (lines.isEmpty()) return emptyList()
        val target = mlKitLanguage(targetLanguage)
        return TranslationBatcher.batch(lines).flatMap { batch ->
            val source = detectSource(batch.joinToString(" ").take(400), target)
            val translator = translatorFor(source, target)
            download(translator)
            batch.map { line -> translateLine(translator, line) }
        }
    }

    private suspend fun translateLine(translator: Translator, line: String): String {
        if (line.isBlank()) return line
        return runCatching { translator.translate(line).awaitTask() }.getOrDefault(line)
    }

    private suspend fun download(translator: Translator) {
        val conditions = DownloadConditions.Builder().build()
        translator.downloadModelIfNeeded(conditions).awaitTask()
    }

    private fun translatorFor(sourceLanguage: String, targetLanguage: String): Translator =
        translators.getOrPut("$sourceLanguage->$targetLanguage") {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(sourceLanguage)
                    .setTargetLanguage(targetLanguage)
                    .build(),
            )
        }

    private suspend fun detectSource(text: String, target: String): String {
        if (text.isBlank()) return TranslateLanguage.ENGLISH
        val tag = runCatching { languageIdentifier.identifyLanguage(text).awaitTask() }.getOrNull()
        val detected = tag?.takeIf { it != UNDEFINED_LANGUAGE_TAG }
            ?.let { TranslateLanguage.fromLanguageTag(it) }
        return (detected ?: TranslateLanguage.ENGLISH).takeIf { it != target }
            ?: TranslateLanguage.ENGLISH
    }

    private fun mlKitLanguage(tag: String): String =
        TranslateLanguage.fromLanguageTag(tag) ?: TranslateLanguage.VIETNAMESE

    private suspend fun <T> com.google.android.gms.tasks.Task<T>.awaitTask(): T =
        suspendCancellableCoroutine { continuation ->
            addOnSuccessListener { value -> if (continuation.isActive) continuation.resume(value) }
            addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(error) }
            addOnCanceledListener { if (continuation.isActive) continuation.cancel() }
        }

    companion object {
        const val ID = "mlkit-on-device"
        /** ML Kit's language identifier returns "und" when it cannot decide. */
        private const val UNDEFINED_LANGUAGE_TAG = "und"
    }
}
