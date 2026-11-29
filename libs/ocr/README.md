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
│   ├── PpOcr.kt          the pipeline: lazy per-script sessions, det → crop → cls → rec
│   ├── TextFingerprint.kt text-mask fingerprint, normalised distance, FrameGate
│   ├── BlankRegion.kt    is there a glyph on screen at all
│   ├── CropPrep.kt       width cap and background dimming before recognition
│   └── CueMerge.kt       join the cue runs a sampler split (Ratcliff/Obershelp ratio)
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
./gradlew -p libs/ocr :test :jvm:test          # 74 core + 11 in :jvm, no Android SDK needed
./gradlew -p libs/ocr test                     # adds :android, needs ANDROID_HOME like the app
./gradlew -p libs/ocr :android:testDebugUnitTest   # 6 resume/verification tests on the JVM
./gradlew -p libs/ocr :android:assembleRelease [-PocrRuntime=full]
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

## Change detection before recognition

Five utilities decide which frames and crops deserve a recognition call at all. They are pure Kotlin in
the core module — no ONNX Runtime, no Android — and they are ported from CapCap under Apache-2.0; see
[THIRD-PARTY.md](THIRD-PARTY.md) for the exact source functions and the licence notice.

| type | question it answers |
|---|---|
| `TextFingerprint` | is this the same caption as the frame I just read? |
| `FrameGate` | the stateful wrapper: `Changed`, `SameAsPrevious`, `Blank`, `ChangedWithNoText` |
| `BlankRegion` | is there anything on screen worth reading? |
| `CropPrep` | cap the width, and push everything that is not a glyph down to 20 % |
| `CueMerge` | join the cue runs a frame sampler split |

The fingerprint is not a hash of the pixels. It is a mask of the pixels that could be subtitle text —
white (`v > 160`, `s < 60`) or amber-yellow (hue 15..40 on OpenCV's 0..179 scale, `s > 40`, `v > 130`)
in HSV — and two masks are compared as *differing active pixels over the union of active pixels*. That
normalisation is the whole trick: a caption is a few hundred active pixels in a crop of a hundred
thousand, so dividing by the crop area would call any two captions identical, while dividing by the union
measures how much of the ink moved. A panning background under a static caption scores 0.0; a new line
scores 0.2–0.7.

### The calls the app makes

```kotlin
// one gate per run, reused across frames
val gate = FrameGate()   // threshold 0.10, the source project's calibrated default

for (frame in sampledFrames) {
    val crop = frame.cropTo(box)                    // RAW crop: the gate measures the picture as it is
    when (gate.classify(crop)) {
        FrameGate.Decision.SameAsPrevious -> emit(lastText)      // no recognition
        FrameGate.Decision.Blank -> Unit                          // nothing on screen, no cue
        FrameGate.Decision.ChangedWithNoText -> endCue()           // the caption left
        FrameGate.Decision.Changed -> {
            if (BlankRegion.isBlank(crop)) endCue()
            else emit(engine.recognize(CropPrep.prepareForOcr(crop), Script.CHINESE))
        }
    }
}

// after the run
val merged = CueMerge.merge(rawCues)   // List<OcrCue>; 500 ms gap, 0.85 similarity
```

**The tolerance is not optional here.** `FrameGate` compares with one pixel of slack by default, and on
this video's own captions that is the difference between working and not working: a one-pixel shift of the
crop scores 0.28–0.34 with an exact comparison — above the 0.10 threshold, so every frame would be
re-recognised — and 0.000–0.001 with one pixel of slack. A different caption still scores 1.0. CapCap does
not need the slack because it crops a fixed band; our pipeline crops a box that is re-measured every frame.
`TextFingerprint.distance(a, b)` stays exact by default and takes `tolerance = 1` explicitly.

Three things about the order above, all of them deliberate:

- **Fingerprint and blank test on the raw crop**, dimming only on the way into the recogniser. Dimming
  first would change the mask and make the comparison answer a different question than the one it was
  calibrated for.
- **`ChangedWithNoText` is not `Blank`.** Text disappearing is the end of a cue and has to be reported;
  an empty frame while nothing was ever there is not worth a callback.
- **The gate never invents a cue's end.** It says "no glyphs this frame"; whether that closes the cue is
  the cue builder's decision, because a single missed frame in a dim scene must not split a line.

`CropPrep.prepareForOcr` is the whole pre-recognition pass in one call: `capWidth(960)` then
`dimBackground(0.20)`. On our 576×1024 sample neither the cap nor the resize fires (the crop is narrower
than 960), so it costs one mask pass and one copy per recognised crop.

### Where it pays, measured on the product video

576×1024, 30 fps, 11 m 07 s, 2670 frames at 4 fps, 523 detector cues. Desktop JVM.

| crop | path | recognition calls saved |
|---|---|---|
| caption-tight box | frame-driven | **40.4 %** |
| band `0,0.68,1,0.17`, 1 px slack | frame-driven | **7.4 %** (18 % with 3 px) |
| band / caption-tall | per-cue (what the app ships) | 3.6 % / 5.4 % |

The gate is only as good as its crop, and the band row explains why. Inside one cue, consecutive *band*
masks sit 0.29–0.48 apart — well above the 0.10 threshold — because only 52–56 % of the active mask falls
inside the caption's own box; the rest is scene. The yellow window (hue 15..40, `s > 40`, `v > 130`) is a
skin-tone and warm-light window as much as a subtitle window, so a torso lit behind the captions enters the
mask and churns every frame. Compression is not the cause: the same window scores 9.0 % on lossless PNG and
9.2 % on JPEG quality 3.

So: crop tight around the caption before gating — that is what `frame.cropTo(box)` in the sample above
means, and it is the difference between 40 % and 7 %. On the per-cue path the app ships today, the gate
removes about 5 % of the calls, which is not worth the wiring on its own; the blank guard is the part that
earns its place there.

### Measuring it on a video

```bash
ffmpeg -i sample.mp4 -vf fps=4 /tmp/frames/f%06d.jpg
# cue windows from our own detector, on the same frames
./gradlew -p libs/detect run --args="--dir /tmp/frames --fps 4 --out /tmp/cues.csv"
# the gate's savings, both paths
./gradlew -p libs/ocr :jvm:frameGate -PgateArgs="--frames /tmp/frames --fps 4 --rect 0,0.68,1,0.17 --cues /tmp/cues.csv"
```

`scan` reports a frame-driven run (how many recognitions a full video costs when unchanged frames are
skipped); `cues` reports the per-cue path the app ships today (how many cue midpoints are
fingerprint-identical to the one before, and how many are blank).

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
- Adding `libs/ocr` to the app increases the APK by the amounts in
  [Models and packaging](#models-and-packaging) — read that section before turning it on in a release
  build. The default runtime fits the budget; `-PocrRuntime=full` is the one that does not.
- The engine and ML Kit can coexist: wrap the existing ML Kit path in `OcrEngine` and hand both to
  `OcrAbRunner` to get per-engine mean/p50/p95 from one pass over a real video.

## Models and packaging

Two tiers, both of them measured end to end. The engine picks the best one whose files are present;
`ModelPolicy.FAST` pins the bundled one, `ModelPolicy.AUTO` (the default) takes the upgrade.

| tier | detector | recogniser | where it lives | size | accuracy |
|---|---|---|---|---|---|
| `v6-bundled` | `PP-OCRv6_det_small.onnx` 9.93 MB | `PP-OCRv6_rec_tiny.onnx` 4.49 MB + its 27 KB dictionary | inside the APK (assets) | 14.45 MB | 4.72 % CER (50 adjudicated crops) |
| `v6-accurate` | the same detector | `PP-OCRv6_rec_small.onnx` 21.23 MB, dictionary inside the ONNX metadata | `filesDir/ocr-models/`, downloaded | 21.2 MB download | **2.50 % CER** (same 50 crops) |

Both CER figures are on the same 50 hand-adjudicated crops, so they compare directly. Against the
large model's output over all 464 crops the bundled tier sits at 3.33 % — a different reference, not
a better number.

The bundled tier is what a fresh install with no network reads with — proven, not assumed: the three
files extracted from a built APK, with nothing else on the model path, recognise the sample crops
correctly. The accurate recogniser is a single file with a single SHA-256, installed by
`ModelInstaller`, which streams to `<name>.part`, hashes while it writes, and only renames into place
after the size and hash match. A failed, cancelled or half-copied install leaves the bundled tier
answering exactly as before.

**Measured APK cost**, not arithmetic: a throwaway app module built with and without the library,
arm64-v8a + armeabi-v7a, `assembleRelease`, no minification.

| build | APK | delta |
|---|---|---|
| baseline, no OCR | 0.65 MB (0.62 MiB) | — |
| + this library, default (`onnxruntime-mobile:1.18.0`) | **21.2 MB (20.2 MiB)** | **+20.5 MB (+19.6 MiB)** |
| + this library, `-PocrRuntime=full` | 75.7 MB (72.2 MiB) | +75.0 MB (+71.6 MiB) |

So the shipped configuration costs **+20.5 MB / 19.6 MiB for both ABIs — inside the 25 MB budget
whichever way it is read** — of which 14.45 MB is models and 6.4 MB is the runtime. `mobile` is the
default precisely so that nobody ships 66 MB by forgetting a flag; `-PocrRuntime=full` remains for a
size-is-no-object build or for comparing kernels.

`models/` holds only what ships. `models-extra/` holds benchmark-only weights: `det_tiny` (1.83 MB,
committed so the "tiny" numbers stay reproducible) and `rec_small`, which is gitignored and fetched:

```bash
python3 libs/ocr/tools/fetch_models.py --out libs/ocr/models-extra --set small
```

### Asking the person for the download

The default host is this repository's own release (`ocr-models-v6`), not a third-party CDN: the person
using the app is in Vietnam, where ModelScope is not reliably reachable, and a 21 MB download that
times out is a feature that does not exist. The upstream copy stays available as
`v6RecSmallFromModelScope`, with the same size and hash pinned. Licence and attribution for every
weight are in [MODEL-LICENSES.md](MODEL-LICENSES.md).

`ModelInstaller.requiredBytes` is 21 234 383 — a constant, available before anything is fetched, so
the prompt can say "21 MB" rather than discovering it — and `remainingBytes` is what a *second*
attempt still has to move.

`install()` is suspend and **resumable**: an interrupted transfer keeps its `.part` file, and the next
call asks the server for the remainder with a `Range` request instead of starting over, so a phone
that loses a metered connection does not pay for the same bytes twice. A `200` response to a ranged
request means the server ignored it, and the file is restarted rather than corrupted by appending.
Cancelling the coroutine stops the transfer and keeps the bytes for a later resume; `discardPartial()`
throws them away. `state` walks
`Available(remaining) -> Downloading(got, total) -> Verifying -> Installed`, with `Interrupted(bytesKept)`
for a stoppable loss and `Failed(retryable)` for a real refusal — and every non-installed state leaves
the engine running on the bundled tier. Nothing here fires unless `install()` is called; there is no
background fetch and no telemetry.

### Which engine is talking

Every answer carries the model that produced it — `OcrResult.modelId`, e.g.
`v6-accurate:PP-OCRv6_rec_small.onnx` — and `OcrEngineState.Ready` carries it too, next to the
engine id. A pipeline that switches engines silently is a bug that looks like success, so this is the
value the session log should record per crop and the UI can show on a debug line. The preference that
moves the default between tiers is one SharedPreferences key, `ocr.model_policy` (`AUTO` or `FAST`),
read by `OcrSettings`: the person's device numbers can change the default without a rebuild.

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

## Where the bytes go

| piece | arm64-v8a | armeabi-v7a |
|---|---|---|
| `onnxruntime-android` 1.32.0 `libonnxruntime.so` | 34.75 MB | 24.69 MB |
| `onnxruntime-mobile` 1.18.0 (reduced ops) | 3.56 MB | 2.57 MB |
| bundled models + dictionary (assets, shared) | 14.45 MB | 14.45 MB |

The runtime is the whole problem, and the models are the rest of it: the full ONNX Runtime alone
would add 71.6 MB to a two-ABI APK, which is why the shipped default is the mobile runtime at
+20.5 MB measured. See [Models and packaging](#models-and-packaging).

## Not verified

- Everything above is a desktop JVM measurement. Per-crop latency on a real arm64 phone, model load
  time on a cold start, and memory use are unmeasured.
- `onnxruntime-mobile:1.18.0` builds and links, and every one of the 28 operators these models use is
  named in its binary, but it has not been run against them on a device. Treat it as a candidate
  until a device smoke test passes.
- Korean and Japanese recognition are wired but unmeasured: the corpus is Chinese.
- The orientation classifier (`useCls`) is implemented and off by default; subtitle crops are upright
  by construction, and enabling it has not been measured on real footage.
