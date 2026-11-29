# Model provenance and licences

The model weights this library bundles or downloads are not ours. They are redistributed under the
Apache License 2.0, and this file records where each one comes from so that a release can carry the
attribution it owes.

| file | shipped | upstream | licence |
|---|---|---|---|
| `PP-OCRv6_det_small.onnx` (9.93 MB) | in the APK | RapidOCR `v3.10.0`, `onnx/PP-OCRv6/det/PP-OCRv6_det_small.onnx` | Apache-2.0 |
| `PP-OCRv6_rec_tiny.onnx` (4.49 MB) | in the APK | RapidOCR `v3.10.0`, `onnx/PP-OCRv6/rec/PP-OCRv6_rec_tiny.onnx` | Apache-2.0 |
| `pp-ocrv6_rec_tiny_dict.txt` (27 KB) | in the APK | extracted from the recogniser's own ONNX metadata | Apache-2.0 |
| `PP-OCRv6_rec_small.onnx` (21.23 MB) | downloaded | RapidOCR `v3.10.0`, mirrored on this repository's release `ocr-models-v6` | Apache-2.0 |
| `PP-OCRv6_det_tiny.onnx` (1.83 MB) | benchmark only | RapidOCR `v3.10.0` | Apache-2.0 |

The weights are trained by PaddleOCR and packaged for ONNX Runtime by RapidOCR. No modifications were
made to any of them.

## Attribution to carry

- **PaddleOCR** — Copyright PaddlePaddle Authors, Apache License 2.0,
  <https://github.com/PaddlePaddle/PaddleOCR/blob/main/LICENSE>
- **RapidOCR** — Copyright (c) 2021 RapidOCR Authors, Apache License 2.0,
  <https://github.com/RapidAI/RapidOCR/blob/main/LICENSE>
- **RapidOCR ONNX model release** — <https://www.modelscope.cn/models/RapidAI/RapidOCR>
- **Apache License 2.0 text** — <https://www.apache.org/licenses/LICENSE-2.0>

A distributed build should include the Apache-2.0 text and the two notices above, in the app's
licences screen or an `assets/NOTICE` file. The release that hosts the downloaded weights,
`ocr-models-v6`, repeats this in its own description.

## If the weights ever need to move

The download host is one constant, `ModelBundleSpec.v6RecSmall`, and the upstream copy is kept beside
it as `v6RecSmallFromModelScope`. Sizes and SHA-256 are pinned for both, so switching hosts is a
one-line change that either verifies or fails loudly.
