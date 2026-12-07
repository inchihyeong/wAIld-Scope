"""Crop a labelled image set the way the edge pipeline does, for Re-ID benchmarking.

The benchmark in benchmark_embedding_models.py was first run on full frames, which
is not what production scores: the edge sends one crop per track
(CORE_AI_SYNC.md 4.3), and MiewID is trained on animal crops. Full frames leave
most of the background in the embedding, so a model that scores the scene rather
than the animal looks better than it is.

Detection and crop geometry are copied from edge_ai/pipeline/{detector,cropper}.py
so the output matches what the Jetson produces. The one deliberate difference is
the runtime: the Jetson runs a TensorRT .engine built on that device, this runs
the source .pt on whatever torch is available. Same weights, same preprocessing
parameters, so boxes should agree to within rounding.

    python poc/crop_with_megadetector.py \
        --image-dir /data/test_images --manifest /data/poc/embedding-benchmark.leopard-cat.csv \
        --weights /data/MDV6-yolov10-c.pt --out-dir /data/test_images_crop
"""

import argparse
import csv
import json
from pathlib import Path

import cv2
import numpy as np

# edge_ai/pipeline/config.py - keep in lockstep.
DETECTOR_IMGSZ = 640
CONF_THRES = 0.25
NMS_IOU = 0.45
ANIMAL_CLASS_IDX = 0  # MDV6: {0: animal, 1: person, 2: vehicle}
MIN_OBJECT_AREA_RATIO = 0.01
BBOX_MARGIN = 0.10
MIN_CROP = 128
TARGET_SIZE = 224
JPEG_QUALITY = 90


def crop_with_margin(frame, xyxy):
    """edge_ai/pipeline/cropper.py:crop_with_margin"""
    h, w = frame.shape[:2]
    x1, y1, x2, y2 = xyxy
    bw, bh = x2 - x1, y2 - y1
    mx, my = bw * BBOX_MARGIN, bh * BBOX_MARGIN

    x1 = max(0, int(round(x1 - mx)))
    y1 = max(0, int(round(y1 - my)))
    x2 = min(w, int(round(x2 + mx)))
    y2 = min(h, int(round(y2 + my)))

    if x2 - x1 < MIN_CROP or y2 - y1 < MIN_CROP:
        return None
    return frame[y1:y2, x1:x2]


def resize_with_padding(crop, target=TARGET_SIZE):
    """edge_ai/pipeline/cropper.py:resize_with_padding"""
    h, w = crop.shape[:2]
    scale = target / max(h, w)
    new_w, new_h = max(1, round(w * scale)), max(1, round(h * scale))
    resized = cv2.resize(crop, (new_w, new_h), interpolation=cv2.INTER_AREA)

    canvas = np.zeros((target, target, 3), dtype=np.uint8)
    top = (target - new_h) // 2
    left = (target - new_w) // 2
    canvas[top:top + new_h, left:left + new_w] = resized
    return canvas


def detect_animals(model, frame):
    """edge_ai/pipeline/detector.py:detect - same thresholds, same area filter."""
    results = model.predict(
        frame,
        imgsz=DETECTOR_IMGSZ,
        conf=CONF_THRES,
        iou=NMS_IOU,
        classes=[ANIMAL_CLASS_IDX],
        verbose=False,
    )
    h, w = frame.shape[:2]
    frame_area = h * w
    out = []
    for box in results[0].boxes:
        x1, y1, x2, y2 = (float(v) for v in box.xyxy[0])
        if ((x2 - x1) * (y2 - y1)) / frame_area < MIN_OBJECT_AREA_RATIO:
            continue
        out.append(((x1, y1, x2, y2), float(box.conf[0])))
    return out


def manifest_images(manifest: Path) -> list[str]:
    rows = []
    with manifest.open(encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#") or not line.strip():
                continue
            rows.append(line)
    return [row["image"] for row in csv.DictReader(rows)]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--image-dir", type=Path, required=True)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--weights", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    args = parser.parse_args()

    from ultralytics import YOLO

    model = YOLO(str(args.weights))
    report = {"crops": [], "no_detection": [], "below_min_crop": [], "multi_detection": []}

    for rel in manifest_images(args.manifest):
        src = args.image_dir / rel
        frame = cv2.imread(str(src))
        if frame is None:
            report["no_detection"].append({"image": rel, "reason": "unreadable"})
            continue

        detections = detect_animals(model, frame)
        if not detections:
            report["no_detection"].append({"image": rel, "reason": "no animal above threshold"})
            continue
        if len(detections) > 1:
            report["multi_detection"].append({"image": rel, "count": len(detections)})

        # Phase 5 picks the representative frame by quality; with one still image
        # per file the analogue is the highest-confidence box.
        xyxy, confidence = max(detections, key=lambda d: d[1])
        crop = crop_with_margin(frame, xyxy)
        if crop is None:
            report["below_min_crop"].append({"image": rel, "xyxy": [round(v, 1) for v in xyxy]})
            continue

        dst = args.out_dir / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        cv2.imwrite(str(dst), resize_with_padding(crop), [cv2.IMWRITE_JPEG_QUALITY, JPEG_QUALITY])

        h, w = frame.shape[:2]
        report["crops"].append({
            "image": rel,
            "confidence": round(confidence, 4),
            "xyxy": [round(v, 1) for v in xyxy],
            "frame": [w, h],
            "box_area_ratio": round(((xyxy[2] - xyxy[0]) * (xyxy[3] - xyxy[1])) / (w * h), 4),
        })

    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
