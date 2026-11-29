# Third-party attribution: CapCap

`libs/ocr` contains Kotlin code that re-expresses change-detection and preprocessing techniques from
**CapCap**, a Windows desktop video-localisation application.

| | |
|---|---|---|
| Project | CapCap |
| Repository | https://github.com/notepower2k1/CapCap |
| Licence | Apache License 2.0 (full text: [LICENSE-APACHE-2.0.txt](LICENSE-APACHE-2.0.txt)) |
| Version read | commit [`68a124bd6543d5b50f72449649b2e51ab6608770`](https://github.com/notepower2k1/CapCap/commit/68a124bd6543d5b50f72449649b2e51ab6608770), 2026-11-28 |
| Language of origin | Python |

## What was taken

Only techniques. No CapCap source file, in whole or in part, was copied into this repository, and no
Python is shipped or executed here. Each Kotlin file names the CapCap file and function it derives
from in its header.

| Kotlin file | CapCap source | What the technique is |
|---|---|---|
| `src/main/kotlin/dev/videosub/ocr/TextFingerprint.kt` | `app/ocr_processor.py` — `_crop_hash`, `_hamming_distance` | Fingerprint a subtitle crop by a mask of caption-coloured pixels (white, amber-yellow in HSV) instead of by raw luminance, and compare two masks as differing active pixels over their union. |
| `src/main/kotlin/dev/videosub/ocr/BlankRegion.kt` | `app/ocr_processor.py` — `_is_blank_region` | Two-stage empty-frame test: a flat-and-bright-or-black rejection, then a glyph guard that refuses to drop a frame holding fewer than 20 bright pixels but real texture. |
| `src/main/kotlin/dev/videosub/ocr/CropPrep.kt` | `app/ocr_processor.py` — `_dim_background_for_ocr`, `ocr_frame`, `MAX_CROP_WIDTH` | Multiply non-caption pixels down to 20 % of their value before recognition, guarded against masks that are empty or cover more than half the crop; cap crop width at 960 px. |
| `src/main/kotlin/dev/videosub/ocr/CueMerge.kt` | `app/ocr_processor.py` — `_merge_adjacent`, `_texts_equal` | Join consecutive cues across a gap of at most 0.5 s when the text is identical, ≥ 0.85 similar on two lines longer than three characters, or a ≤ 3-character reading contained in the longer one. |

## Changes from the original

The Kotlin is written against this repository's own types (`RgbImage`, `OcrCue`) and its own
conventions: `RgbImage` is packed ARGB rather than OpenCV BGR, so the colour conversion is
reimplemented with OpenCV's 8-bit HSV semantics (hue on 0..179, saturation on 0..255) to keep the
published thresholds meaningful. Reductions that only exist to serve CapCap's desktop workflow
(environment-variable toggles, the CUDA and RapidOCR engine plumbing, the profiling dictionary, the
`SequenceMatcher` junk/popular heuristics that cannot fire on a subtitle-length string) were dropped.
`CueMerge.similarity` is a from-scratch implementation of Ratcliff/Obershelp matching — the algorithm
Python's `difflib` reports — and its tests pin the values against `difflib` itself.

The measurement CLI in `jvm/src/main/kotlin/dev/videosub/ocr/bench/FrameGateCli.kt` is ours; CapCap
reports the same counters through its progress log rather than a standalone tool.

## Licence notice for CapCap

CapCap is licensed under the Apache License, Version 2.0. A copy is included in this directory as
[LICENSE-APACHE-2.0.txt](LICENSE-APACHE-2.0.txt). The licence requires that this project:

- state the changes made to the original work — the table above and each file's header do that;
- retain the copyright and attribution notices — this file does that;
- include a copy of the licence — `LICENSE-APACHE-2.0.txt` does that.

CapCap itself carries no NOTICE file, so no NOTICE text is reproduced. This project is not endorsed
by and is not affiliated with CapCap or its author.
