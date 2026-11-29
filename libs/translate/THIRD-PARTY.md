# Third-party attribution: CapCap

The prompt structure and the batch-context strategy in this module re-express techniques from **CapCap**,
a Windows desktop video-localisation application, Apache License 2.0.

| | |
|---|---|
| Project | CapCap |
| Repository | https://github.com/notepower2k1/CapCap |
| Licence | Apache License 2.0 — [LICENSE-APACHE-2.0.txt](LICENSE-APACHE-2.0.txt) |
| Version read | commit `68a124bd6543d5b50f72449649b2e51ab6608770`, 2026-11-28 |
| Language of origin | Python |

| This module | CapCap source | What the technique is |
|---|---|---|
| `Prompts.kt` — `SUBTITLE_SYSTEM_PROMPT` | `app/translation/prompts/subtitle_translation.system.md`, `app/translation/prompts/presets/zh_short_drama.md` | A priority order for conflicting instructions, scene-level reading of a whole batch before translating any line, an anti-flip mandate for Vietnamese address forms with the hostile-scene exception, and short-drama vocabulary. |
| `DialogueContext.kt` — `DialogueContextAnalyzer`, `DIALOGUE_CONTEXT_SYSTEM_PROMPT` | `app/translation/context_analyzer.py` — `learn_dialogue_context` | One analysis pass over the transcript that produces character profiles and two-way address rules before any batch is translated. |
| `DialogueContext.kt` — `ContextBriefCleaner` | `app/translation/context_analyzer.py` — `clean_dialogue_context` | Strip fences, LaTeX arrows and preambles from a model-written brief, and bound its length. |
| `AddressLedger.kt` | `app/translation/context_analyzer.py` — `RollingContextLedger`, `update_ledger_from_batch`, `build_rolling_context_guidance` | Carry the last source→translation pairs, the scene register and the confirmed relationship terms from one batch to the next so a long video's pronouns do not drift. |
| `BatchingTranslator` — `sequentialContext` | `app/translation/orchestrator.py` — `_run_ai_batches_sequential` | Translate batches in order and hand each one the memory of the ones before it. |

## Changes from the original

All of it is written as this library's own Kotlin against its own types (`TranslationRequest`,
`TranslationProvider`, `TextCompletion`), not translated from the Python. Deliberate differences:

- the analysis samples the transcript instead of reading the first 200 cues, so a character introduced in
  the second half of a video is still in the casting sheet;
- the guidance is injected into the *user* message rather than the system message, so a provider that
  reuses `SUBTITLE_SYSTEM_PROMPT` gets it with no second integration point;
- the register rule is a co-occurrence count over whole Vietnamese words (`mày`/`tao`, `anh`/`em`,
  `tôi`) rather than a keyword list plus a single-pronoun frequency count, because a first-person word
  alone says nothing about who is being addressed;
- the relationship table is data (`AddressLedger.RELATIONSHIPS`) and only confirms a term the translation
  already used; nothing here imposes a Vietnamese word on the translator;
- sequential mode is opt-in, and there is no provider fallback chain in this module.

No CapCap source file, in whole or in part, was copied, and no Python is shipped or executed here.
`libs/ocr/THIRD-PARTY.md` documents the image-side techniques taken from the same project.
