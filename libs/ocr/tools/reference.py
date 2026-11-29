#!/usr/bin/env python3
"""Run RapidOCR's own ONNX pipeline over the corpus, as ground truth and as a speed cross-check.

This is the reference the Kotlin engine is checked against: same models, same maths, different
language. Any disagreement between the two is a porting bug in one of them, which is why the report
quotes Kotlin-vs-Python CER before it quotes any accuracy number.

    python3 reference.py --crops corpus/crops --manifest corpus/manifest.json \
        --models ~/.capy/work/models --engine small --out reference-small.json
"""
import argparse
import json
import os
import time

import numpy as np
import cv2
from rapidocr import RapidOCR


def make(engine, models_dir):
    det = os.path.join(models_dir, f"PP-OCRv6_det_{engine}.onnx")
    rec = os.path.join(models_dir, f"PP-OCRv6_rec_{engine}.onnx")
    for p in (det, rec):
        if not os.path.isfile(p):
            raise SystemExit(f"missing model {p}")
    params = {
        # match the Kotlin engine: no letterbox preprocessor, no orientation classifier, and the
        # detector never upscales past the crop (see DetConfig in the library)
        "Global.use_preprocess_img": False,
        "Global.use_cls": False,
        "Global.use_det": True,
        "Global.use_rec": True,
        "Det.limit_side_len": 960,
        "Det.limit_type": "max",
        "Det.model_path": det,
        "Rec.model_path": rec,
    }
    return RapidOCR(params=params)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--crops", required=True)
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--models", required=True)
    ap.add_argument("--engine", default="small")
    ap.add_argument("--out", required=True)
    ap.add_argument("--limit", type=int, default=0)
    args = ap.parse_args()

    ocr = make(args.engine, args.models)
    manifest = json.load(open(args.manifest))
    entries = manifest["crops"][: args.limit or None]

    # warm up on a few crops so the first number is not a cold session
    for e in entries[:5]:
        ocr(os.path.join(args.crops, e["file"]))

    results = []
    t_all = time.perf_counter()
    for e in entries:
        path = os.path.join(args.crops, e["file"])
        t0 = time.perf_counter()
        out = ocr(path)
        ms = (time.perf_counter() - t0) * 1000
        el = [float(v or 0.0) for v in (out.elapse_list or [0, 0, 0])]
        texts = list(out.txts) if out.txts else []
        scores = list(out.scores) if out.scores else []
        results.append({
            "id": e["id"],
            "text": " ".join(texts).strip(),
            "lines": texts,
            "confidence": float(np.mean(scores)) if len(scores) else 0.0,
            "totalMs": round(ms, 2),
            "detMs": round(float(el[0]) * 1000, 2),
            "clsMs": round(float(el[1]) * 1000, 2),
            "recMs": round(float(el[2]) * 1000, 2),
        })
    wall = time.perf_counter() - t_all

    totals = sorted(r["totalMs"] for r in results)
    dets = sorted(r["detMs"] for r in results)
    recs = sorted(r["recMs"] for r in results)

    def pct(xs, p):
        return xs[min(len(xs) - 1, int((len(xs) - 1) * p / 100))]

    doc = {
        "engine": args.engine,
        "implementation": "python rapidocr (onnxruntime " + __import__("onnxruntime").__version__ + ")",
        "python": __import__("sys").version.split()[0],
        "crops": results,
        "summary": {
            "count": len(results),
            "wallSeconds": round(wall, 1),
            "meanTotalMs": round(float(np.mean(totals)), 2),
            "p50TotalMs": pct(totals, 50),
            "p95TotalMs": pct(totals, 95),
            "meanDetMs": round(float(np.mean(dets)), 2),
            "p95DetMs": pct(dets, 95),
            "meanRecMs": round(float(np.mean(recs)), 2),
            "p95RecMs": pct(recs, 95),
            "emptyText": sum(1 for r in results if not r["text"]),
        },
    }
    json.dump(doc, open(args.out, "w"), ensure_ascii=False, indent=1)
    print(json.dumps(doc["summary"], indent=1))


if __name__ == "__main__":
    main()
