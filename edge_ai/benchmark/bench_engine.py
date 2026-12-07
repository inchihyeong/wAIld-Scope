#!/usr/bin/env python3
"""단일 모델을 로드하고 FPS를 측정한다. 결과는 stdout에 JSON 한 줄(BENCH_RESULT_JSON:...)로 출력.
run_benchmark.sh가 이 스크립트를 매 모델마다 별도의 `docker run` 프로세스로 실행하므로,
한 모델 로드/추론 중 OOM이 나서 프로세스가 죽어도 다른 모델 측정에는 영향이 없다.
"""
import sys
import json
import time
import argparse


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("--imgsz", type=int, default=640)
    ap.add_argument("--warmup", type=int, default=10)
    ap.add_argument("--samples", type=int, default=50)
    ap.add_argument("--image", default="samples/images/val/1 (54).jpg")
    args = ap.parse_args()

    result = {
        "model": args.model,
        "imgsz": args.imgsz,
        "warmup_rounds": args.warmup,
        "sample_count": args.samples,
        "load_success": False,
        "load_time_s": None,
        "avg_fps": None,
        "avg_ms": None,
        "error": None,
    }

    try:
        import cv2
        from ultralytics import YOLO

        img = cv2.imread(args.image)
        if img is None:
            raise RuntimeError(f"이미지를 읽을 수 없음: {args.image}")

        t0 = time.perf_counter()
        model = YOLO(args.model, task="detect")
        model.predict(img, imgsz=args.imgsz, verbose=False)  # 최초 1회 = 로드+컨텍스트 생성 포함
        result["load_time_s"] = round(time.perf_counter() - t0, 3)
        result["load_success"] = True

        for _ in range(args.warmup):
            model.predict(img, imgsz=args.imgsz, verbose=False)

        t0 = time.perf_counter()
        for _ in range(args.samples):
            model.predict(img, imgsz=args.imgsz, verbose=False)
        dt = time.perf_counter() - t0

        result["avg_ms"] = round(dt / args.samples * 1000, 3)
        result["avg_fps"] = round(args.samples / dt, 2)

    except Exception as e:
        result["error"] = f"{type(e).__name__}: {e}"

    print("BENCH_RESULT_JSON:" + json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()
