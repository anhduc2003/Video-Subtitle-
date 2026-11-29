# `libs/detect` — position-free subtitle region detector

Standalone Kotlin/JVM library (no Android dependencies, no ML Kit) that finds burned-in
subtitle text anywhere in a video frame, follows it while it moves, and turns it into cue
tracks whose boxes can drive masking and Vietnamese text placement.

## API

```kotlin
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)
data class TextBlock(val box: Box, val score: Float)
data class TimedBox(val timeMs: Long, val box: Box)
data class CueTrack(val startMs: Long, val endMs: Long, val boxes: List<TimedBox>, val stableBox: Box)

class SubtitleTracker(config: TrackerConfig = TrackerConfig()) {
    fun reset()
    fun accept(argb: IntArray, width: Int, height: Int, timestampMs: Long): List<CueTrack>
    fun finish(): List<CueTrack>
    // gating + diagnostics
    fun lastFrameStats(): FrameStats
    fun session(): SessionStats
}

fun CueTrack.boxAt(timeMs: Long): Box   // box to mask / place text at, per presentation time
```

Everything else in `TrackerConfig` has a default, so `SubtitleTracker()` is the whole setup.
`accept` returns cues that *finished* before the given timestamp; `finish()` flushes the rest.
Feed ARGB_8888 pixels (`Bitmap.getPixels(..., offset, stride)` output); the tracker analyses at
most `sampleFps` frames per second and skips frames that arrive sooner, so a 30 fps decode loop
can pass every frame.

Gating for "no readable subtitles found": `tracker.session().textFrameRatio` (share of analysed
frames that carried subtitle-like text) and `tracker.lastFrameStats().subtitleLike`. A video with
no burned-in text sits at 0; the sample video sits at 0.83.

## Algorithm

**Per frame** (`FrameAnalyzer`), nothing is assumed about position:

1. `luma = (77 R + 150 G + 29 B) >> 8`.
2. Outline map: the dark mask (`luma < 70`) dilated by `outlineRadiusPx` (2) rows and columns,
   done as two separable sliding-window passes.
3. Text mask: bright pixels (`luma > 195`) that sit on that outline map, with a local gradient
   floor (`|dx| + |dy| > 45` or near-white) so flat bright surfaces do not qualify.
4. Connected components by horizontal runs + union-find over runs of adjacent rows (8-connected),
   with per-component bbox/ink/edge counts. Components that are too small, too thin, solid
   (`ink/area > 0.66`) or hairline are dropped.
5. Lines: a row ink profile gives baseline bands; bands with a clean valley are split so stacked
   lines never fuse; within a band, column gaps wider than ~2 line heights split separate objects.
   A segment becomes a line box when it has at least two glyph shapes, plausible ink density,
   glyphs on one baseline, and edges that are not all on the box border (a hollow rectangle or a
   lamp is not text).
6. Blocks: lines stacked within `lineMergeRatios` (1.5) line heights and horizontally overlapping
   become one block, so a two-line caption is one box (up to `maxLinesPerCue`).

**Across frames** (`SubtitleTracker`):

* Content identity is a mask comparison: Jaccard distance between this frame's glyph mask and the
  previous sample's, over the intersection of the boxes and also shift-aligned by the box
  movement. Normalising by ink rather than area matters: thin or dim captions cover a few percent
  of their box and would otherwise look "unchanged" when their text changes.
* Match first, close later. A cue matches a block when the glyphs are the same and the box is in
  the same neighbourhood (overlap or centre within `motionTolerancePx`), which also covers a
  caption that moved. Only then does a cue close: on different glyphs in its own place (a new
  line) or when it stays unmatched past `maxGapMs`.
* Cue times: first sample − half a sample interval to last sample + half an interval, dropped
  below `minCueMs`; a cue whose padded end and a new cue's padded start are within `maxGapMs`
  with the same glyph signature resume as one cue.
* Static suppression: a 16 px cell grid tracks (a) how long each cell's luma has been unchanged
  and (b) how often each cell carried text ink across the stream. A block whose cells are mostly
  frozen for `staticSuppressMs` or mostly present in `staticPresenceRatio` of frames is a logo,
  watermark, or overlay and is dropped before cue building.
* `stableBox` is the union of a cue's boxes padded by 18 % of the height, clamped to the frame,
  for OCR cropping; `boxes` is what the mask and the text placement follow.

All per-frame buffers are reused; a frame at 576x1024 costs 4.8 ms on the verification machine
(2 vCPU cloud box, JDK 21), 16 ms for a real 1080x1920 frame, and at most ~45 ms in the
pathological case of pure random noise at 1080x1920.

## Build and test

```bash
gradle -p libs/detect test          # 12 JUnit 5 tests on synthetic frames
gradle -p libs/detect installDist   # CLI at libs/detect/build/install/video-subtitle-detect/bin/
```

Requires JDK 17+ and Gradle 8.x. The Kotlin plugin version is pinned in `settings.gradle.kts`
(`pluginManagement`), so this directory builds on its own and can also be included as a
subproject without a version clash.

## CLI

```bash
video-subtitle-detect --dir /path/to/frames --fps 4 --out cues.csv --emit-samples samples.csv
video-subtitle-detect --dir /path/to/frames --fps 4 --stats          # per-frame diagnostics
video-subtitle-detect --dir /path/to/frames --fps 4 --ascii 305000   # text mask + boxes at a time
video-subtitle-detect --dir /path/to/frames --fps 4 --diff 306000:307000
video-subtitle-detect --bench 1080x1920                              # timing
```

Frames come from `ffmpeg -i video.mp4 -vf fps=4 -q:v 3 out/f_%05d.jpg`. Cue table columns:
`idx,startMs,endMs,left,top,right,bottom,movePx,samples`. `movePx` is the largest centre
displacement between consecutive sampled boxes of that cue.

## Measured on `sample-zh.mp4` (576x1024, 30 fps, 11 m 07 s)

| | |
|---|---|
| cues | 496 |
| median / mean cue duration | 1000 ms / 1159 ms (p90 1750 ms) |
| timeline covered by cues | 86 % |
| cues fully inside the known caption band (rows 700–870) | 421 (85 %) |
| cues elsewhere | 75 |
| frame cost (accept only) | p50 4.8 ms, p95 5.7 ms |
| frames with subtitle-like text | 2211 / 2670 (83 %) |

## Integrating into the app

`settings.gradle.kts`: `include(":libs:detect")` — and `app/build.gradle.kts`:
`implementation(project(":libs:detect"))`. The root build supplies the Kotlin JVM plugin
(version in its own `pluginManagement`); this module deliberately does not pin one.

```kotlin
val pixels = IntArray(w * h)
bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
val finished = tracker.accept(pixels, w, h, presentationTimeMs)
```

The renderer uses `cue.boxAt(presentationTimeMs)` for the mask rectangle and text placement, so a
caption that moves mid-cue is masked and replaced where it currently is.
