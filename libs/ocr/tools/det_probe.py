#!/usr/bin/env python3
"""Python half of the detector bisect: dump the network input, output and boxes for one crop.

    python3 det_probe.py --image crops/c0007.png --models ~/.capy/work/models --engine tiny \
        --dump-input /tmp/py-in.f32 --dump-prob /tmp/py-prob.f32

Run the same crop through `:jvm`'s DetDebug and compare the two dumps; identical inputs and outputs
mean any difference is in post-processing, different inputs mean it is in the resize or normalise.
"""
import argparse
import os
import struct

import cv2
import numpy as np
from rapidocr import RapidOCR


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--image", required=True)
    ap.add_argument("--models", required=True)
    ap.add_argument("--engine", default="tiny")
    ap.add_argument("--det-limit", type=int, default=960)
    ap.add_argument("--det-limit-type", default="max")
    ap.add_argument("--thresh", type=float, default=0.3)
    ap.add_argument("--box-thresh", type=float, default=0.5)
    ap.add_argument("--dump-input")
    ap.add_argument("--dump-prob")
    args = ap.parse_args()

    det_path = os.path.join(args.models, f"PP-OCRv6_det_{args.engine}.onnx")
    rec_path = os.path.join(args.models, f"PP-OCRv6_rec_{args.engine}.onnx")
    ocr = RapidOCR(params={
        "Global.use_preprocess_img": False,
        "Global.use_cls": False,
        "Det.limit_side_len": args.det_limit,
        "Det.limit_type": args.det_limit_type,
        "Det.thresh": args.thresh,
        "Det.box_thresh": args.box_thresh,
        "Det.model_path": det_path,
        "Rec.model_path": rec_path,
    })
    det = ocr._load_det_model()

    img = cv2.imread(args.image)
    img = cv2.cvtColor(img, cv2.COLOR_BGR2RGB)
    h, w = img.shape[:2]
    pre = det.get_preprocess()
    tensor = pre(img)
    print(f"image={w}x{h} detInput={tensor.shape[3]}x{tensor.shape[2]}")

    preds = det.session(tensor)
    prob = preds[0, 0]
    print(f"probMap={prob.shape[1]}x{prob.shape[0]} min={prob.min():.4f} max={prob.max():.4f} "
          f"mean={prob.mean():.4f}")
    print(f"aboveThresh={int((prob > args.thresh).sum())}")

    if args.dump_input:
        with open(args.dump_input, "wb") as f:
            f.write(tensor.astype("<f4").tobytes())
        print(f"wrote {args.dump_input} ({tensor.size} floats)")
    if args.dump_prob:
        with open(args.dump_prob, "wb") as f:
            f.write(prob.astype("<f4").tobytes())
        print(f"wrote {args.dump_prob} ({prob.size} floats)")

    boxes, scores = det.postprocess_op(preds, (h, w))
    print(f"boxes={len(boxes)}")
    for i, (b, s) in enumerate(zip(boxes, scores)):
        pts = " ".join(f"({p[0]:.1f},{p[1]:.1f})" for p in b)
        print(f"  box{i} score={s:.3f} {pts}")


if __name__ == "__main__":
    main()
