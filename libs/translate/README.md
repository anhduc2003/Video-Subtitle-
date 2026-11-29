# libs/translate

The translation layer of the video-subtitle app: subtitle lines in, Vietnamese subtitles out, through any
OpenAI-compatible endpoint (DeepSeek, OpenAI, Grok, a local llama.cpp/Ollama gateway).

A standalone Gradle Kotlin/JVM project with no Android dependency, so it can be tested on the JVM and then
adapted by the app to whatever transport and storage it has.

## Wiring it into the app

Composite build, from the app's `settings.gradle.kts`:

```kotlin
includeBuild("libs/translate")
```

and in the app module:

```kotlin
implementation("dev.videosub:translate")
```

`java.net.http.HttpClient` does not exist on Android. The app's provider therefore implements
`TranslationProvider` over its own HTTP client (OkHttp) and reuses the rest of this module unchanged:
`SUBTITLE_SYSTEM_PROMPT`, `buildSubtitleUserPrompt`, `TranslationResponseParser`,
`subtitleMaxTokens`, `BatchingTranslator`, `LruTranslationCache`, `LineBudget`. That is a small file; see
"Porting the provider to Android" below.

## Using it

```kotlin
val provider = OpenAiCompatibleProvider(
    baseUrl = "https://api.deepseek.com/v1",
    model = "deepseek-chat",
    apiKey = keyFromSecureStorage,          // null for a keyless local gateway
)
val translator = BatchingTranslator(provider, maxLinesPerBatch = 20, maxCharsPerBatch = 2000, maxConcurrency = 2)

val request = TranslationRequest(
    lines = cues.map { SubtitleLine(it.id, it.text, maxChars = 18) },
    sourceLanguage = "zh",
    targetLanguage = "vi",
    contextLines = emptyList(),
    glossary = mapOf("师父" to "sư phụ"),
)
val result = translator.translateAll(request) { done, total -> progress(done, total) }
// result.translations: same order and size as request.lines
// result.failedIndexes: cue ids that fell back to the Chinese source text
```

The app can also translate one batch itself by calling `provider.translate(request)` directly; the provider
never batches and never retries, so it is safe to call from anywhere.

## Context: the casting sheet and the running memory

A batch of twenty cues is translated with no idea what the previous twenty decided, so the same character
can be `anh` in batch 3, `tôi` in batch 7 and `mày` in batch 12. Chinese hides the relationship inside 你
and 我; Vietnamese has to name it on every line. Two optional pieces close that gap. Both are ported
from CapCap (Apache-2.0, technique only — see `libs/ocr/THIRD-PARTY.md` for the licence notice that covers
this library too).

**1. A context pass, once per video.** `DialogueContextAnalyzer` sends the transcript — sampled, at most
`cueBudget` cues, half from the opening and the rest spread over the video so a rival introduced late is
still seen — and asks for a casting sheet: characters, roles, and the exact Vietnamese pronoun pair each
relationship keeps, in both directions. It returns a `ContextBrief`, or null when the model's answer was
useless. One request, ~700 output tokens, skippable.

**2. A ledger across batches.** `AddressLedger` records, after every batch, what the Vietnamese actually
chose: the last four source→Vietnamese pairs, the register of the scene (hostile / familiar / formal, read
off the words themselves), and any relationship the source proves and the translation honoured (学长 →
`anh`, 师父 → `sư phụ`). The next batch gets that block and is told not to change it. A line that fell back
to its source text is never recorded: a failed batch is not a decision.

```kotlin
// once, before translating
val completion = provider as TextCompletion              // OpenAiCompatibleProvider implements it
val brief = DialogueContextAnalyzer(completion).analyze(lines, "zh", "vi")

// the run
val translator = BatchingTranslator(
    provider = provider,
    sequentialContext = true,        // batches in order, each one told what the last one chose
    contextBrief = brief,
)
val result = translator.translateAll(TranslationRequest(lines, "zh", "vi"))
```

**`sequentialContext` costs wall-clock time**: the run becomes the sum of the batches instead of the
longest few. It is off by default for that reason. With it off, every batch still gets the casting sheet
(which is where most of the quality comes from) but none of them sees an earlier answer, because a batch
cannot learn from an answer that has not arrived yet.

`buildSubtitleUserPrompt` renders the casting sheet and exactly one continuity block — the ledger's pairs
when there are any, otherwise the caller's `contextLines`. Two blocks saying the same thing in different
words would cost tokens and give the model two competing accounts of the scene.

**Deviation from the source project:** CapCap appends its guidance to the *system* message. Here it goes
into the user message, because it changes per video while the system prompt does not, and because a
provider that shares the constant `SUBTITLE_SYSTEM_PROMPT` (the app's own OkHttp one) then gets the
context for free by calling `buildSubtitleUserPrompt`, with no second integration point to forget.

## The prompt

`SUBTITLE_SYSTEM_PROMPT` in `Prompts.kt` is one constant and the whole quality surface. It carries:

- the output contract: one numbered line per input line, same order, nothing else;
- a spoken-Vietnamese style guide: sentence-final particles, idiom handling, swearing, wuxia/costume
  register, short-drama vocabulary, numbers, machine-translation tics to avoid;
- a priority order (contract and facts, then fidelity, then continuity, then natural speech);
- a "how to read a batch" rule: read all of it before translating any of it, and do not resolve a
  garbled OCR line by inventing the fact it might have been;
- the address-form rules, stated as one decision per relationship that must then hold, with the hostile
  case called out as the exception a model flips on most often (a threat is `mày - tao` or `tôi - cô`,
  never `anh - em`);
- Hán-Việt naming and glossary rules;
- a length rule for subtitle boxes;
- four few-shot examples, one of them a hostile exchange and one a line that continues a chosen pair.

`buildSubtitleUserPrompt` adds the per-batch job, the glossary, the per-line character limits, the casting
sheet, one continuity block, and the numbered source lines. `SUBTITLE_RETRY_INSTRUCTION` is prepended
when the first answer broke the numbering rule.

Tuning the prompt means editing that constant; nothing else in the library hardcodes wording.

## Failure modes handled

| Failure | Where | Behaviour |
|---|---|---|
| Answer wrapped in a code fence, led by "Here is the translation:" | `TranslationResponseParser` | fences unwrapped, preamble and trailing notes dropped |
| Renumbered from 0, or numbered from another range | parser | realigned by number, or treated as plain order |
| All lines crammed onto one physical line | parser | split at inline numbers |
| Fewer or more lines than asked | `OpenAiCompatibleProvider` | one retry with the strict instruction, then per-line fallback to the source text, reported in `failedIndexes` |
| A line echoed in Chinese, or answered with pinyin plus Chinese | parser | that slot is rejected, retried, then falls back alone |
| Line over `maxChars` | `LineBudget` | cut at the last word boundary that fits |
| HTTP 429, 5xx, timeout, dropped connection | `BatchingTranslator` | up to 3 attempts per batch with exponential backoff (250 ms doubling, capped at 8 s) |
| HTTP 401/403/404, malformed gateway response | `BatchingTranslator` | no retry, the batch falls back to source |
| Caller cancels | `BatchingTranslator`, provider | in-flight HTTP futures are cancelled, queued batches never start, no partial result is returned |
| Re-run of the same video | `LruTranslationCache` | served from memory, no network |

If every line ends up in `failedIndexes`, the provider is unusable (wrong key, wrong model name, dead
gateway); the library still returns a playable result so the app can decide whether to surface an error.

## Cache

`LruTranslationCache` is keyed by provider id, model, target language, glossary and source text. One
process-wide instance is the default so a second run is free without wiring. To keep it across app
restarts, implement `TranslationCache` over Room/DataStore, or persist `snapshot()` rows
(`key` + `translation`) and `restore()` them at startup. Keys are SHA-256 digests, so they are stable and
safe to use as a primary key.

## Porting the provider to Android

Everything except `OpenAiCompatibleProvider` is platform-neutral. On Android, write a provider that:

1. builds the body with `Json`-equivalent fields: `model`, `messages` (system `SUBTITLE_SYSTEM_PROMPT`, user
   `buildSubtitleUserPrompt(request, strict)`), `temperature = 0.2`, `max_tokens = subtitleMaxTokens(request)`,
   `stream = false`;
2. posts to `{baseUrl}/chat/completions`, adding `Authorization: Bearer` only when a key exists;
3. reads `choices[0].message.content` and passes it to `TranslationResponseParser.parseAndValidate`;

and `BatchingTranslator` handles the rest.

## Tests

`./gradlew test` runs 129 tests against a fake `com.sun.net.httpserver` gateway, so no API key is needed:

- happy path, keyless auth, prompt content, error bodies, timeouts, non-JSON answers;
- wrong line count then strict retry, fences and preamble, renumbering, one-line batches, echoes;
- batching boundaries by lines and by characters, order under out-of-order completion, concurrency bound,
  retry and backoff, fallback, cancellation, cache hits, progress;
- the context layer: LaTeX arrows and preambles in a model-written brief, the clue sampler's order and
  spread, the register reader's whole-word matching, the relationship table only confirming what the
  translation chose, and the ledger's dedupe and window;
- the carrier: three batches over the real provider, HTTP and batcher, asserting that batch 2's request
  body holds batch 1's source→Vietnamese pair, that a failed batch teaches nothing, and that a parallel
  run gets the casting sheet but no memory;
- `src/test/resources/zh-sample.txt`: real simplified-Chinese subtitle lines OCR'd from the product's own
  sample video, driven through the real provider, HTTP layer, parser and batcher. It proves the pipeline
  handles real input; it does not prove the model's Vietnamese is good, because the test cannot call one.
