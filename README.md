# Phụ Đề Việt — burned-in subtitle translation for Android

Picks a video whose subtitles are burned into the picture, finds the captions, reads every line with
its timing, translates it into Vietnamese, and exports a new video where the Vietnamese line sits
where the original was — the original masked out, on the original cue timing. One tap, no retiming.

Phase 1: a working vertical slice and the package skeleton later work fans out from.

## Build

```bash
./scripts/setup-android.sh     # SDK 35 + build-tools into /opt/android-sdk, writes local.properties
./gradlew test                 # JVM unit tests
./gradlew assembleDebug        # debug APK
```

Requires JDK 17+. The SDK is deliberately outside the checkout; `local.properties` is ignored.

## Layout

One `:app` module, Kotlin 2.2, Compose Material 3, single activity, MVVM.

```
dev.videosub.vi
├── pipeline/   contracts and models every other package shares, plus the stage runner
├── detect/     where the captions are, frame by frame
├── ocr/        ML Kit Text Recognition v2 (Latin + Chinese), text normalising, cue building
├── translate/  translation backends behind one interface
├── render/     Media3 Transformer export with the subtitle burned in
├── data/       content probing, MediaStore export, settings, encrypted secrets
└── ui/         Compose screens and the state machine's ViewModel
```

The rule that keeps the packages fan-out-safe: `ui`, `detect`, `ocr`, `translate`, `render` and
`data` do not import each other. They meet in `pipeline`, which holds the interfaces and the data
they exchange. `AppContainer` (root package) is the only place that names concrete implementations.

## Pipeline

| Stage | Interface | Phase-1 implementation |
| --- | --- | --- |
| Analyze | `MediaProbe` | `ContentResolverVideoProbe` — duration, upright size, fps, size, decodable video track |
| Detect | `SubtitleDetector` | `RegionScanSubtitleDetector` — row scoring over sampled frames, tracks of boxes |
| Read | `SubtitleOcr` | `MlKitSubtitleOcr` — 4 fps, crop follows the caption box, script auto-guess |
| Translate | `TranslationProvider` | `MlKitOnDeviceProvider` (default), `OpenAiCompatibleProvider` |
| Render | `VideoRenderer` | `Media3VideoRenderer` — `OverlayEffect` + `CanvasOverlay` per frame |
| Export | `MediaPublisher` | `MediaStorePublisher` — `Movies/VideoSubVi/` |

Progress is one percentage built from fixed stage weights, so the UI never learns how the stages
divide the work.

### Captions move

Burned-in captions are not a fixed rectangle. The detector reports tracks of boxes over time, the OCR
stage crops each sampled frame at that frame's box, and every cue carries the boxes its text was seen
in. The renderer looks up the box for the presentation time it is drawing and draws the mask and the
Vietnamese line there, so a caption that moves between cues — or drifts during one — is followed.

### Adding a translation provider

One file implementing `pipeline.TranslationProvider`, one entry in
`translate.ProviderRegistry.definitions`, and one `provider_<labelKey>` string. The settings sheet
renders it, the review screen offers it, no caller changes. Kiro's free tier is already there as a
preset: it is the OpenAI-compatible adapter pointed at a local gateway.

API keys are encrypted with an AES-256-GCM key in the Android Keystore, are never logged, and are
never shown back in the UI.

### Adding an OCR script

Add the `com.google.mlkit:text-recognition-<script>` dependency, add the value to
`pipeline.OcrScript`, add one entry to the recogniser map in `MlKitSubtitleOcr`, and add a
`script_<labelKey>` string. Latin and Chinese are bundled; the selector offers Auto plus every
bundled script.

## Tests

`./gradlew test` covers cue building and merging, band scoring on synthetic frames, translation
batching and OpenAI-compatible response parsing against a MockWebServer, and the SubRip writer.

`SampleProbeTest` is an offline acceptance probe that runs the same scoring and cue-building code on
frames extracted from a real video. It skips when no extracted frames are present, so a clean
checkout stays green.

## Not verified here

No device or emulator was available, so nothing that needs Android runtime is verified: Media3
export, ML Kit OCR and translation, MediaStore writing, playback. See the pull request for the exact
device checklist.
