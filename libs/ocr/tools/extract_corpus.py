#!/usr/bin/env python3
"""Build the OCR benchmark corpus from a video with burned-in subtitles.

Two inputs come from the app's own detector (`libs/detect` CLI, run at 4 fps):

    cue table      idx,startMs,endMs,left,top,right,bottom,movePx,samples
    sample table   cue,timeMs,left,top,right,bottom

For each cue the crop is cut from the *same frame the detector measured* -- the 4 fps grid frame
`n` holds content at `t = n*250 + 100 ms`, and the sample table gives the box at that time -- so the
box and the pixels always agree. Taking the frame at the cue midpoint instead would pair a box with a
frame it was never measured on, which is exactly how an annotation drifts off its caption.

    python3 extract_corpus.py --video sample-zh.mp4 --cues cues.csv --samples samples.csv \
        --out corpus/ --manifest corpus/manifest.json

The video is never written anywhere by this script: frames are streamed through a pipe as raw RGB.
"""
import argparse
import json
import os
import subprocess
import sys

import numpy as np

FRAME_MS = 250          # 4 fps sampling grid
GRID_OFFSET_MS = 100    # frame n holds content at n*250 + 100 ms (measured, see reports/VIDE-4.md)


def read_csv(path):
    rows = []
    with open(path) as f:
        header = f.readline().strip().split(",")
        for line in f:
            line = line.strip()
            if not line:
                continue
            parts = line.split(",")
            rows.append({k: int(float(v)) for k, v in zip(header, parts)})
    return rows


def pick_samples(cues, samples, min_ink=40):
    """For each cue, the analysed sample nearest its midpoint, with its own box."""
    by_cue = {}
    for s in samples:
        by_cue.setdefault(s["cue"], []).append(s)
    picked = []
    for cue in cues:
        cands = by_cue.get(cue["idx"])
        if not cands:
            continue
        mid = (cue["startMs"] + cue["endMs"]) // 2
        s = min(cands, key=lambda r: abs(r["timeMs"] - mid))
        picked.append((cue, s))
    return picked


def luma_of(rgb):
    # cast first: numpy keeps uint8 through `uint8 * 150`, so the sum would wrap
    r = rgb.astype(np.int32)
    return (77 * r[:, :, 0] + 150 * r[:, :, 1] + 29 * r[:, :, 2]) >> 8


def ink_count(rgb):
    luma = luma_of(rgb)
    dark = luma < 70
    d = dark.copy()
    for k in (1, 2):
        d[k:, :] |= dark[:-k, :]
        d[:-k, :] |= dark[k:, :]
    return int(((luma > 195) & d).sum())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--video", required=True)
    ap.add_argument("--cues", required=True)
    ap.add_argument("--samples", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--pad", type=int, default=8, help="pixels of context around the detector box")
    ap.add_argument("--min-ink", type=int, default=300, help="drop crops with less ink than this")
    ap.add_argument("--fps", type=float, default=4.0)
    ap.add_argument("--width", type=int, default=576)
    ap.add_argument("--height", type=int, default=1024)
    args = ap.parse_args()

    cues = read_csv(args.cues)
    samples = read_csv(args.samples)
    picked = pick_samples(cues, samples)
    print(f"{len(cues)} cues, {len(picked)} with a sample box", file=sys.stderr)

    os.makedirs(args.out, exist_ok=True)
    W, H = args.width, args.height

    # cue index -> list of (sample, cue); a cue can appear once
    wanted = {}
    for cue, s in picked:
        n = round((s["timeMs"] - GRID_OFFSET_MS) / FRAME_MS)
        wanted.setdefault(n, []).append((cue, s))
    print(f"{len(wanted)} distinct frames to cut", file=sys.stderr)

    cmd = [
        "ffmpeg", "-v", "error", "-i", args.video,
        "-vf", f"fps={args.fps}", "-pix_fmt", "rgb24", "-f", "rawvideo", "-",
    ]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE, bufsize=W * H * 3 * 8)
    entries = []
    n = 0
    frame_bytes = W * H * 3
    while True:
        buf = p.stdout.read(frame_bytes)
        if len(buf) < frame_bytes:
            break
        jobs = wanted.get(n)
        n += 1
        if not jobs:
            continue
        rgb = np.frombuffer(buf, np.uint8).reshape(H, W, 3)
        for cue, s in jobs:
            left = max(0, s["left"] - args.pad)
            top = max(0, s["top"] - args.pad)
            right = min(W, s["right"] + args.pad)
            bottom = min(H, s["bottom"] + args.pad)
            if right - left < 8 or bottom - top < 8:
                continue
            crop = np.ascontiguousarray(rgb[top:bottom, left:right])
            ink = ink_count(crop)
            if ink < args.min_ink:
                continue
            cid = f"c{len(entries):04d}"
            path = os.path.join(args.out, cid + ".png")
            # write the crop with ffmpeg so no python imaging dependency is needed
            subprocess.run(
                ["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24",
                 "-s", f"{right-left}x{bottom-top}", "-i", "-", path],
                input=crop.tobytes(), check=True)
            entries.append({
                "id": cid,
                "cueIndex": cue["idx"],
                "timeMs": s["timeMs"],
                "detectorBox": {"left": s["left"], "top": s["top"], "right": s["right"], "bottom": s["bottom"]},
                "cropBox": {"left": left, "top": top, "right": right, "bottom": bottom},
                "width": right - left,
                "height": bottom - top,
                "ink": ink,
                "cueStartMs": cue["startMs"],
                "cueEndMs": cue["endMs"],
                "file": os.path.basename(path),
            })
    p.stdout.close()
    p.wait()

    with open(args.manifest, "w") as f:
        json.dump({
            "video": {"width": W, "height": H, "fps": args.fps, "gridOffsetMs": GRID_OFFSET_MS},
            "count": len(entries),
            "crops": entries,
        }, f, indent=1, ensure_ascii=False)
    print(f"wrote {len(entries)} crops to {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
