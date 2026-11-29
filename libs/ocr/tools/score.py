#!/usr/bin/env python3
"""Score OCR runs against a reference transcription and print the table the report quotes.

    python3 score.py --reference corpus/reference-small.json \
        --run corpus/kotlin-tiny.json --run corpus/python-tiny.json \
        --crops corpus/crops --manifest corpus/manifest.json

CER is Levenshtein distance over Unicode code points divided by the reference length, summed over
the corpus (`corpus_cer`) and also reported as the mean of per-crop CER (`mean_cer`). Whitespace is
removed from both sides first: PP-OCR segments Chinese by spacing and a translator does not care,
so counting spaces would measure tokenisation, not reading.

Crops are bucketed by mean luma so a section can answer "how does it do on the bright, low-contrast
captions", which is the case the person's video has plenty of.
"""
import argparse
import json
import os
import sys
import unicodedata

import numpy as np

try:
    import cv2
except ImportError:  # pragma: no cover
    cv2 = None


def strip_spaces(s):
    return "".join(ch for ch in s if not ch.isspace())


def levenshtein(a, b):
    if a == b:
        return 0
    if not a:
        return len(b)
    if not b:
        return len(a)
    prev = list(range(len(b) + 1))
    cur = [0] * (len(b) + 1)
    for i, ca in enumerate(a, 1):
        cur[0] = i
        for j, cb in enumerate(b, 1):
            cost = 0 if ca == cb else 1
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
        prev, cur = cur, prev
    return prev[len(b)]


def by_crop(payload):
    return {c["id"]: c for c in payload["crops"]}


def bucket_of(luma):
    if luma < 90:
        return "dark (<90)"
    if luma < 140:
        return "mid (90-140)"
    if luma < 180:
        return "bright (140-180)"
    return "very bright (>=180)"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--reference", required=True)
    ap.add_argument("--run", action="append", required=True, help="engine result json, name=path")
    ap.add_argument("--crops")
    ap.add_argument("--manifest")
    ap.add_argument("--json-out")
    ap.add_argument("--detail-out")
    args = ap.parse_args()

    ref = by_crop(json.load(open(args.reference)))
    runs = {}
    for spec in args.run:
        name, _, path = spec.partition("=")
        runs[name] = by_crop(json.load(open(path)))

    luma = {}
    if args.crops and args.manifest and cv2 is not None:
        manifest = json.load(open(args.manifest))
        for e in manifest["crops"]:
            path = os.path.join(args.crops, e["file"])
            img = cv2.imread(path)
            if img is None:
                continue
            luma[e["id"]] = float(img.mean())

    ids = [i for i in ref if all(i in r for r in runs.values())]
    ids.sort()
    if not ids:
        sys.exit("no overlapping crop ids between reference and runs")

    rows = []
    for cid in ids:
        r = strip_spaces(ref[cid]["text"])
        entry = {"id": cid, "reference": ref[cid]["text"], "refLen": len(r), "luma": luma.get(cid)}
        for name, run in runs.items():
            t = strip_spaces(run[cid]["text"])
            entry[name] = {
                "text": run[cid]["text"],
                "cer": (levenshtein(r, t) / len(r)) if r else (0.0 if not t else 1.0),
                "dist": levenshtein(r, t),
                "ms": run[cid]["totalMs"],
            }
        rows.append(entry)

    def summ(name):
        dist = sum(e[name]["dist"] for e in rows)
        ref_chars = sum(e["refLen"] for e in rows)
        cers = sorted(e[name]["cer"] for e in rows)
        ms = sorted(e[name]["ms"] for e in rows)
        exact = sum(1 for e in rows if e[name]["cer"] == 0)
        bad = sum(1 for e in rows if e[name]["cer"] > 0.5)
        empty = sum(1 for e in rows if not strip_spaces(e[name]["text"]))
        return {
            "name": name,
            "crops": len(rows),
            "corpusCer": dist / ref_chars if ref_chars else 0.0,
            "meanCer": float(np.mean(cers)),
            "medianCer": float(np.median(cers)),
            "exact": exact,
            "exactPct": 100.0 * exact / len(rows),
            "over50pct": bad,
            "empty": empty,
            "meanMs": float(np.mean(ms)),
            "p50Ms": ms[int((len(ms) - 1) * 0.50)],
            "p95Ms": ms[int((len(ms) - 1) * 0.95)],
            "maxMs": ms[-1],
        }

    summaries = [summ(n) for n in runs]

    print(f"\n## Accuracy and latency, {len(rows)} crops\n")
    head = "| engine | corpus CER | mean CER | median CER | exact | >50% wrong | empty | mean ms | p50 ms | p95 ms |"
    print(head)
    print("|---|---|---|---|---|---|---|---|---|---|")
    for s in summaries:
        print("| {name} | {corpusCer:.3%} | {meanCer:.1%} | {medianCer:.1%} | {exact} ({exactPct:.0f}%) | "
              "{over50pct} | {empty} | {meanMs:.1f} | {p50Ms:.1f} | {p95Ms:.1f} |".format(**s))

    if luma:
        print("\n### CER by background brightness\n")
        print("| brightness | crops | " + " | ".join(s["name"] for s in summaries) + " |")
        print("|---|---|" + "---|" * len(summaries))
        for bucket in ["dark (<90)", "mid (90-140)", "bright (140-180)", "very bright (>=180)"]:
            sel = [e for e in rows if e["luma"] is not None and bucket_of(e["luma"]) == bucket]
            if not sel:
                continue
            cells = []
            for s in summaries:
                d = sum(e[s["name"]]["dist"] for e in sel)
                n = sum(e["refLen"] for e in sel)
                cells.append(f"{(d / n if n else 0):.1%}")
            print(f"| {bucket} | {len(sel)} | " + " | ".join(cells) + " |")

    if args.json_out:
        json.dump({"summaries": summaries, "lumaBuckets": luma}, open(args.json_out, "w"), indent=1)
    if args.detail_out:
        json.dump(rows, open(args.detail_out, "w"), ensure_ascii=False, indent=1)
    print()
    for s in summaries:
        print(f"{s['name']}: corpus CER {s['corpusCer']:.2%}, exact {s['exact']}/{s['crops']}, "
              f"mean {s['meanMs']:.1f} ms, p95 {s['p95Ms']:.1f} ms")


if __name__ == "__main__":
    main()
