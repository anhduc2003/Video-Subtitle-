#!/usr/bin/env python3
"""Download PP-OCRv6 ONNX models and their dictionaries from the versioned RapidOCR release.

The tiny set is committed under `libs/ocr/models` and is what the Android module bundles. The small
set is 31 MB of weights and is not in git; fetch it here to reproduce the accuracy comparison.

    python3 fetch_models.py --out /tmp/ocr-models --set all

Every file comes from one immutable tag, and each download is checked against the size the catalogue
records; a truncated download is the one failure mode that otherwise shows up as a mysterious
`InvalidProtobuf` from ONNX Runtime much later.
"""
import argparse
import os
import urllib.request

BASE = "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx"

FILES = {
    "PP-OCRv6/det/PP-OCRv6_det_tiny.onnx": 1_829_618,
    "PP-OCRv6/rec/PP-OCRv6_rec_tiny.onnx": 4_489_813,
    "PP-OCRv6/det/PP-OCRv6_det_small.onnx": 9_929_594,
    "PP-OCRv6/rec/PP-OCRv6_rec_small.onnx": 21_234_383,
}

SETS = {
    "tiny": ["PP-OCRv6/det/PP-OCRv6_det_tiny.onnx", "PP-OCRv6/rec/PP-OCRv6_rec_tiny.onnx"],
    "small": ["PP-OCRv6/det/PP-OCRv6_det_small.onnx", "PP-OCRv6/rec/PP-OCRv6_rec_small.onnx"],
}


def dictionaries(models_dir):
    """The recogniser dictionaries live in the ONNX metadata; extract them to plain text."""
    try:
        import onnxruntime as ort
    except ImportError:
        print("onnxruntime is not installed: pip install onnxruntime. Dictionaries not extracted.")
        return
    for name, out in (
        ("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt"),
        ("PP-OCRv6_rec_small.onnx", "pp-ocrv6_rec_small_dict.txt"),
    ):
        path = os.path.join(models_dir, name)
        if not os.path.isfile(path):
            continue
        session = ort.InferenceSession(path, providers=["CPUExecutionProvider"])
        chars = session.get_modelmeta().custom_metadata_map["character"].splitlines()
        with open(os.path.join(models_dir, out), "w", encoding="utf-8") as f:
            f.write("\n".join(chars))
        print(f"{out}: {len(chars)} entries")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--set", default="tiny", choices=["tiny", "small", "all"])
    args = ap.parse_args()

    wanted = []
    if args.set in ("tiny", "all"):
        wanted += SETS["tiny"]
    if args.set in ("small", "all"):
        wanted += SETS["small"]

    os.makedirs(args.out, exist_ok=True)
    for rel in wanted:
        dest = os.path.join(args.out, os.path.basename(rel))
        expected = FILES[rel]
        if os.path.isfile(dest) and os.path.getsize(dest) == expected:
            print(f"{os.path.basename(rel)}: present")
            continue
        url = f"{BASE}/{rel}"
        print(f"downloading {url}")
        urllib.request.urlretrieve(url, dest)
        size = os.path.getsize(dest)
        if size != expected:
            raise SystemExit(f"{dest}: got {size} bytes, expected {expected}")
        print(f"{os.path.basename(rel)}: {size / 1e6:.2f} MB")
    dictionaries(args.out)


if __name__ == "__main__":
    main()
