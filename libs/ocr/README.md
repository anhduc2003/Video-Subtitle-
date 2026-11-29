# `libs/ocr` — PP-OCR through ONNX Runtime

Offline OCR for burned-in subtitles, replacing Google ML Kit's on-device text recognition. No Play
Services, no network, no telemetry. PaddleOCR's PP-OCR detector and recogniser, ported to Kotlin,
running on ONNX Runtime.

It exists because ML Kit reads bold Chinese badly and the pipeline had no way to see whether another
engine would help. The measured answer is in [Results](#results-desktop-jvm-only): PP-OCR reads
Chinese subtitle crops at **2.5 % CER** (94 % of crops exactly right) and runs in **7–32 ms per
crop** on a desktop JVM, depending on which model set is bundled.

## Layout

```
libs/ocr/
├── src/main/kotlin/dev/videosub/ocr/    pure-Kotlin core: no Android classes, no ONNX Runtime
│   ├── Api.kt            OcrLine, OcrResult, RgbImage, Script
│   ├── ImageOps.kt       bilinear resize (OpenCV half-pixel convention), CHW normalise, warp, rotate
│   ├── Geometry.kt       convex hull, min-area rect, polygon mean, outward offset
│   ├── TextDetector.kt   DB detector: resize, run, threshold, components, boxes, sort
│   ├── TextRecognizer.kt CTC decode against a dictionary, 48 px line preprocessing
│   └── PpOcr.kt          the pipeline: lazy per-script sessions, det → crop → cls → rec
├── ort/OrtInference.kt                  ONNX Runtime behind `Inference`; compiled by :jvm and :android
├── jvm/                                 ONNX Runtime for the desktop, the benchmark, the tests
├── android/                             `OcrEngine` over android.graphics.Bitmap, assets, A/B runner
├── models/                              the bundled model set (see below)
└── tools/                               corpus extraction, Python reference, scoring
```

The split is deliberate: the maths is in the root project with **no** ONNX Runtime dependency, so it
compiles and unit-tests on a plain JVM without a native library, and the two platform modules differ
only in which runtime artifact they link.

```bash
./gradlew -p libs/ocr :test :jvm:test     # 21 core tests + 5 end-to-end, no Android SDK needed
./gradlew -p libs/ocr test                # adds :android, needs ANDROID_HOME like the app does
./gradlew -p libs/ocr :android:assembleRelease [-PocrRuntime=mobile]
```

## API

The app codes against one interface, in the Android module:

```kotlin
interface OcrEngine {
    val id: String
    suspend fun recognize(crop: Bitmap, script: Script): OcrResult
    fun close()
}
```

```kotlin
val engine = PpOcrEngine.create(context, Script.CHINESE)   // suspend; Loading -> Ready
engine.state.collect { /* show "preparing OCR" while it loads */ }
val result = engine.recognize(crop, Script.CHINESE)        // OcrResult(lines, elapsedMs)
```

`PpOcrEngine.create` loads the detector and one recogniser **before it returns**, on
`Dispatchers.Default`, and publishes `OcrEngineState.Loading` → `Ready(coldStartMs)`. Nothing runs on
the main thread, and a second script's recogniser loads only when you ask for it
(`preload(script)`), so a Chinese-subtitle run never pays for Korean models.

`Script` covers `CHINESE`, `LATIN`, `JAPANESE`, `KOREAN`. The PP-OCRv6 multilingual recogniser reads
Chinese (simplified and traditional), Japanese and Latin from **one** 6 904-entry or 18 708-entry
dictionary, so three scripts share one model file. Korean needs its own recogniser: Hangul is not in
that dictionary, and no Korean model is bundled — `recognize(..., Script.KOREAN)` throws a clear
`IllegalStateException` until one is dropped into `filesDir/ocr-models/` (the source is an overlay:
a downloaded model wins over the bundled one).

## Wiring it into the app

The library is not included anywhere yet — it ships as its own Gradle build, like `libs/detect` and
`libs/translate`, so the app thread decides when it lands. Three edits, none of them in this
directory:

```kotlin
// settings.gradle.kts (repository root) — alongside the existing includeBuild blocks
includeBuild("libs/ocr") {
    dependencySubstitution {
        substitute(module("dev.videosub:ocr-android")).using(project(":android"))
    }
}
```

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("dev.videosub:ocr-android")   // -> libs/ocr :android, which carries the core
}
```

```kotlin
// the call site, replacing the ML Kit recognition call
val engine = PpOcrEngine.create(context, Script.CHINESE)          // suspend; show progress
val lines = engine.recognize(bitmap, Script.CHINESE).lines        // per crop
```

Notes that will save a debugging session:

- The models land in the app's **assets root** (`assets/PP-OCRv6_det_tiny.onnx`), because AGP
  packages a source directory flat. That is why `AssetModelSource` takes bare file names.
- `:android` needs `ANDROID_HOME` (or `local.properties`) like the app itself; its `compileSdk`
  is 35.
- Adding `libs/ocr` to the app increases the APK by the amounts in [APK cost](#apk-cost) — read that
  section before turning it on in a release build. `-PocrRuntime=mobile` is the switch that fits
  the budget; the default is the runtime the benchmark was measured on.
- The engine and ML Kit can coexist: wrap the existing ML Kit path in `OcrEngine` and hand both to
  `OcrAbRunner` to get per-engine mean/p50/p95 from one pass over a real video.

## Models

| file | size | what |
|---|---|---|
| `PP-OCRv6_det_tiny.onnx` | 1.83 MB | DB text detector, tiny |
| `PP-OCRv6_rec_tiny.onnx` | 4.49 MB | CTC recogniser, tiny, 6 906 classes |
| `pp-ocrv6_rec_tiny_dict.txt` | 27 KB | the tiny recogniser's dictionary, extracted from the model |

The accurate set (`PP-OCRv6_det_small.onnx` 9.93 MB, `PP-OCRv6_rec_small.onnx` 21.23 MB) is **not**
committed: 31 MB of weights in git for a set nobody has shipped yet. `tools/fetch_models.py` pulls
both sets from the versioned RapidOCR release, and `--models <dir>` points the benchmark at them:

```bash
python3 libs/ocr/tools/fetch_models.py --out /tmp/ocr-models --set all
```

`EngineModels.v6Tiny` and `EngineModels.v6Small` in `PpOcr.kt` name the files; nothing else changes
between them.

## Benchmark

The corpus is 464 crops cut from the person's 11-minute sample: one crop per subtitle cue, at the
cue's midpoint, using the box the app's own detector measured on that exact frame. The video is not
in the repo; the pipeline that produces the corpus from it is:

```bash
# 1. cue table from the app's detector (libs/detect), 4 fps
ffmpeg -i sample-zh.mp4 -vf fps=4 -q:v 2 frames/f%05d.jpg
libs/detect/build/install/video-subtitle-detect/bin/video-subtitle-detect \
    --dir frames --fps 4 --offset-ms 100 --out cues.csv --emit-samples samples.csv

# 2. crops at cue midpoints, with a manifest
python3 libs/ocr/tools/extract_corpus.py --video sample-zh.mp4 --cues cues.csv \
    --samples samples.csv --out corpus/crops --manifest corpus/manifest.json

# 3. a reference transcription and a speed cross-check, from RapidOCR in Python
python3 libs/ocr/tools/reference.py --crops corpus/crops --manifest corpus/manifest.json \
    --models /tmp/ocr-models --engine small --out corpus/reference-small.json

# 4. this engine, on the same crops
./gradlew -p libs/ocr :jvm:installDist
libs/ocr/jvm/build/install/jvm/bin/jvm --manifest corpus/manifest.json --crops corpus/crops \
    --engine small --models /tmp/ocr-models --warmup 12 --repeat 3 --out corpus/kotlin-small.json

# 5. CER, latency and a brightness breakdown
python3 libs/ocr/tools/score.py --reference corpus/reference-small.json \
    --run kotlin-tiny=corpus/kotlin-tiny.json --run kotlin-small=corpus/kotlin-small.json \
    --crops corpus/crops --manifest corpus/manifest.json
```

`tools/det_probe.py` and `:jvm:detDebug` dump one crop's detector input, output and boxes from both
implementations, which is how the port was lined up against the reference when they disagreed:

```bash
python3 libs/ocr/tools/det_probe.py --image crop.png --models /tmp/ocr-models --engine tiny
./gradlew -p libs/ocr :jvm:detDebug --args="--image crop.png --engine tiny"
```

## Results (desktop JVM only)

Machine: 2 vCPU Ubuntu 24.04, JDK 21, ONNX Runtime 1.32.0 CPU, one crop at a time, single-threaded
caller, three repeats per crop with the median reported, 12 warm-up crops. **No device or emulator
was available; every number below is a desktop measurement.** A phone will be slower.

| model set | crops | mean ms | p50 | p95 | det mean | rec mean |
|---|---|---|---|---|---|---|
| tiny (6.3 MB) | 464 native | 7.3 | 7.0 | 11.0 | 1.9 | 4.8 |
| small (31.2 MB) | 464 native | 31.6 | 29.0 | 41.0 | 5.2 | 25.6 |
| tiny | 464 at 2× | 13.4 | 12 | 22 | 6.9 | 5.9 |
| small | 464 at 2× | 45.2 | 41 | 73 | 17.9 | 26.5 |

The 2× rows are the same crops upscaled to 1080p-source size. The detector scales with pixel count
(1.9 → 6.9 ms) and the recogniser barely moves (4.8 → 5.9 ms), because a recogniser line is always
resampled to 48 px tall no matter how big the crop arrives. On high-resolution footage the detector,
not the recogniser, is the part that grows.

Accuracy against a 50-crop transcription produced independently by a vision model and then
adjudicated by hand (`corpus/hand50/`; the eight adjudications and their rule are in the report):

| engine | corpus CER | exact | >50 % wrong |
|---|---|---|---|
| PP-OCRv6 small | 2.50 % | 47/50 | 0 |
| PP-OCRv6 tiny | 3.89 % | 43/50 | 1 |
| RapidOCR small (Python) | 2.50 % | 47/50 | 0 |
| RapidOCR tiny (Python) | 4.17 % | 42/50 | 1 |

The Python rows are the same models through a different implementation: they agree with the Kotlin
port on 47/50 and 43/50 crops, which is what says the port is faithful rather than merely plausible.
Across the full 464 crops the two implementations produce identical strings on 425 of them (91.6 %);
where they differ it is a borderline glyph, and neither is reliably the right one.

## APK cost

| piece | arm64-v8a | armeabi-v7a |
|---|---|---|
| `onnxruntime-android` 1.32.0 `libonnxruntime.so` | 34.75 MB | 24.69 MB |
| `onnxruntime-mobile` 1.18.0 (reduced ops) | 4.29 MB | 3.17 MB |
| tiny models + dictionary (assets, shared) | 6.35 MB | 6.35 MB |

So the tiny model set costs **6.35 MB** — nothing — and **the runtime is the whole problem**: the
full ONNX Runtime adds ~66 MB to an APK carrying arm64 + arm32, which is 2.6× the 25 MB budget.
See the report for the options and the recommendation.

## Not verified

- Everything above is a desktop JVM measurement. Per-crop latency on a real arm64 phone, model load
  time on a cold start, and memory use are unmeasured.
- `onnxruntime-mobile:1.18.0` builds and links, and every one of the 28 operators these models use is
  named in its binary, but it has not been run against them on a device. Treat it as a candidate
  until a device smoke test passes.
- Korean and Japanese recognition are wired but unmeasured: the corpus is Chinese.
- The orientation classifier (`useCls`) is implemented and off by default; subtitle crops are upright
  by construction, and enabling it has not been measured on real footage.
