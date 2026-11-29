package dev.videosub.translate

import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Drives the whole pipeline over real Chinese subtitle text.
 *
 * The lines come from `zh-sample.txt`: subtitle cues OCR'd from the product's own sample video, in playback
 * order, including the awkward ones (a cue that is half a sentence, a cue that is one word). The gateway is
 * fake and answers each numbered line with a marker, so this test verifies *plumbing*: batching boundaries
 * on real text, the HTTP round trip, prompt numbering, defencive parsing, order preservation and the cache.
 *
 * It says nothing about the quality of a real model's Vietnamese. That needs an API key this project does
 * not have; see the report.
 */
class ChineseSampleEndToEndTest {

    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    private fun loadSample(): List<String> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/zh-sample.txt")) {
            "src/test/resources/zh-sample.txt is missing"
        }
        return stream.bufferedReader(Charsets.UTF_8).readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    /**
     * Answers one marker line per numbered source line in the request, the way a well-behaved model would.
     * The marker is the cue's position in the whole sample, not in the batch, so a mis-ordered or
     * mis-batched result shows up as a wrong marker instead of silently matching.
     */
    private fun answerFor(userMessage: String, sample: List<String>): String {
        val sourceBlock = userMessage.substringAfter("---\n", userMessage)
        val entries = Regex("""^(\d{1,3})\. (.*)$""", RegexOption.MULTILINE)
            .findAll(sourceBlock)
            .map { it.groupValues[1].toInt() to it.groupValues[2].trim() }
            .toList()
        return entries.joinToString("\n") { (number, text) ->
            val position = sample.indexOf(text) + 1
            check(position > 0) { "gateway was asked to translate a line that is not in the sample: $text" }
            "$number. Bản dịch $position"
        }
    }

    @Test
    fun `real chinese cues survive batching, the gateway and the parser`() = runBlocking {
        val sample = loadSample()
        assertTrue(sample.size in 30..60, "sample has ${sample.size} lines, expected 30 to 60")
        assertTrue(
            sample.all { TranslationResponseParser.containsChinese(it) },
            "sample must be Chinese; first non-Chinese line: ${sample.firstOrNull { !TranslationResponseParser.containsChinese(it) }}",
        )

        FakeGateway().use { gateway ->
            gateway.responder = { recorded -> FakeGateway.completion(answerFor(recorded.userMessage(), sample)) }
            val provider = OpenAiCompatibleProvider(
                baseUrl = gateway.baseUrl,
                model = "deepseek-chat",
                apiKey = "sk-test-key",
                http = client,
            )
            val translator = BatchingTranslator(
                provider = provider,
                maxLinesPerBatch = 12,
                maxCharsPerBatch = 400,
                maxConcurrency = 2,
                cache = LruTranslationCache(200),
            )
            val request = TranslationRequest(
                lines = sample.mapIndexed { position, text ->
                    SubtitleLine(index = 500 + position, text = text, maxChars = if (position % 2 == 0) 24 else null)
                },
                sourceLanguage = "zh",
                targetLanguage = "vi",
                glossary = mapOf("北京" to "Bắc Kinh"),
            )
            val progress = CopyOnWriteArrayList<Pair<Int, Int>>()

            val result = translator.translateAll(request) { done, total -> progress += done to total }

            assertEquals(sample.size, result.translations.size)
            assertEquals("openai-compatible", result.provider)
            assertEquals(emptySet<Int>(), result.failedIndexes)
            assertEquals(
                sample.indices.map { "Bản dịch ${it + 1}" },
                result.translations,
                "translations must line up with the cues, in order",
            )
            assertEquals(sample.size to sample.size, progress.last())

            assertTrue(gateway.requests.size >= 2, "the sample should need more than one batch")
            assertTrue(
                gateway.requests.all { recorded ->
                    val asked = Regex("""^(\d{1,3})\. .+$""", RegexOption.MULTILINE)
                        .findAll(recorded.userMessage().substringAfter("---\n", ""))
                        .count()
                    asked <= 12
                },
                "a batch went over the line limit",
            )
            assertTrue(
                gateway.requests.all { recorded ->
                    val block = recorded.userMessage().substringAfter("---\n", "")
                    Regex("""^\d{1,3}\. (.*)$""", RegexOption.MULTILINE)
                        .findAll(block)
                        .sumOf { it.groupValues[1].length } <= 400
                },
                "a batch went over the character budget",
            )
            val prompts = gateway.requests.joinToString("\n") { it.userMessage() }
            assertTrue(sample.all { prompts.contains(it) }, "some real cue text never reached the prompt")
            assertTrue(gateway.requests.first().body.contains("STYLE: WRITE SPOKEN VIETNAMESE"))

            val callsAfterFirstRun = gateway.requests.size
            val second = translator.translateAll(request)
            assertEquals(result.translations, second.translations)
            assertEquals(callsAfterFirstRun, gateway.requests.size, "a second run must be free")
        }
    }
}
