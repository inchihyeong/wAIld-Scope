#!/usr/bin/env python3
"""영상 파일로 c vs e 모델을 검증하는 벤치마크 스크립트.

실시간 카메라 파이프라인(pipeline/main.py)과 별개로, 고정된 영상 파일을 처음부터 끝까지
재생하며 track 생성/추적/crop/품질평가까지 실제 파이프라인 모듈(pipeline/*)을 그대로
재사용해 돌린다. 측정치는 전부 조건(imgsz, conf_thres, 입력 영상 메타)과 함께 JSON으로
남기고, quality_score 항목별 기여값도 그대로 로그에 남긴다 (임의 정규화 없음).

track 길이(duration_s)는 실시간 wall-clock이 아니라 프레임 위치 기반의 "영상 자체 시간"으로
계산한다 — 그래야 e처럼 처리 속도가 느린 모델도 영상 내용 기준 track 길이가 왜곡되지 않는다.
평균 FPS(처리 속도)는 별도로 wall-clock 기준으로 측정한다.
"""

import argparse
import json
import logging
import time
from collections import defaultdict
from datetime import datetime, timedelta, timezone
from pathlib import Path

import cv2
from ultralytics import YOLO

from pipeline import config
from pipeline.cropper import make_candidate
from pipeline.quality import compute_quality_score, select_representative_images
from pipeline.tracker import Track, TrackManager, track_frame

logger = logging.getLogger(__name__)
KST = timezone(timedelta(hours=9))


def run_benchmark(model_path: str, imgsz: int, source: str, output_dir: str, tag: str) -> dict:
    cap = cv2.VideoCapture(source)
    if not cap.isOpened():
        raise RuntimeError(f"영상을 열 수 없음: {source}")

    video_fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    total_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    logger.info("입력 영상: %s (%dx%d, %.2ffps, %d프레임, %.2fs)",
                source, width, height, video_fps, total_frames, total_frames / video_fps)

    out_dir = Path(output_dir) / tag
    out_dir.mkdir(parents=True, exist_ok=True)

    t_load0 = time.perf_counter()
    model = YOLO(model_path, task="detect")
    load_time_s = None  # 첫 프레임 처리(모델 컨텍스트 생성 포함) 완료 시점에 확정

    video_start = datetime.now(KST)  # 영상 t=0에 대응하는 기준 시각 (대표이미지 captured_at 계산용)

    def video_time(frame_idx: int) -> float:
        return (video_start + timedelta(seconds=frame_idx / video_fps)).timestamp()

    tracker_mgr = TrackManager()
    candidates_by_track = defaultdict(list)
    all_confidences = []
    track_stats = []
    rep_image_logs = []

    def finalize_track(track: Track):
        candidates = candidates_by_track.pop(track.track_id, [])
        if not track.is_valid():
            logger.info("track %d: 유효성 미달 (valid=%d/%d, %.2fs) -> 통계에서 제외",
                        track.track_id, track.valid_frame_count, track.frame_count, track.duration_s)
            return

        reps, quality_status = select_representative_images(track.track_id, candidates)

        for rep in reps:
            match = next((c for c in candidates if c.captured_at == rep.captured_at), None)
            breakdown = None
            if match is not None:
                _, breakdown = compute_quality_score(match)
                logger.info(
                    "track %d %s: quality_score=%.4f breakdown=%s",
                    track.track_id, rep.file_name, rep.quality_score,
                    {k: round(v, 4) for k, v in breakdown.items()},
                )
            rep_image_logs.append({
                "track_id": track.track_id, "file_name": rep.file_name,
                "quality_score": rep.quality_score, "breakdown": breakdown,
            })
            with open(out_dir / rep.file_name, "wb") as f:
                f.write(rep.jpeg_bytes)

        confs = [c.confidence for c in candidates]
        track_stats.append({
            "track_id": track.track_id,
            "frame_count": track.frame_count,
            "valid_frame_count": track.valid_frame_count,
            "duration_s": round(track.duration_s, 3),
            "rep_image_count": len(reps),
            "avg_conf": round(sum(confs) / len(confs), 4) if confs else None,
            "max_conf": round(max(confs), 4) if confs else None,
            "quality_status": quality_status,
        })
        logger.info("track %d 종료: frame=%d valid=%d duration=%.2fs rep_images=%d status=%s",
                    track.track_id, track.frame_count, track.valid_frame_count,
                    track.duration_s, len(reps), quality_status)

    error_info = None
    frame_idx = 0
    t_proc0 = time.perf_counter()

    try:
        while True:
            ok, frame = cap.read()
            if not ok:
                break

            tracked = track_frame(model, frame, imgsz=imgsz)
            if load_time_s is None:
                load_time_s = round(time.perf_counter() - t_load0, 3)

            now_ts = video_time(frame_idx)
            captured_at = datetime.fromtimestamp(now_ts, tz=KST)

            for track_id, det in tracked:
                all_confidences.append(det.confidence)
                cand = make_candidate(frame, det.xyxy, det.confidence, captured_at=captured_at)
                if cand is not None:
                    candidates_by_track[track_id].append(cand)

            for track in tracker_mgr.update(tracked, now=now_ts):
                finalize_track(track)

            frame_idx += 1

    except Exception as e:
        error_info = {"frame_idx": frame_idx, "error": f"{type(e).__name__}: {e}"}
        logger.error("처리 중 예외 발생 (frame_idx=%d, 처리 완료 프레임=%d): %s", frame_idx, frame_idx, e)

    finally:
        cap.release()

    for track in tracker_mgr.end_all():
        finalize_track(track)

    wall_elapsed = time.perf_counter() - t_proc0
    avg_fps = frame_idx / wall_elapsed if wall_elapsed > 0 else None

    conf_summary = None
    if all_confidences:
        s = sorted(all_confidences)
        n = len(s)
        conf_summary = {
            "count": n, "min": round(s[0], 4), "max": round(s[-1], 4),
            "mean": round(sum(s) / n, 4), "median": round(s[n // 2], 4),
        }

    return {
        "tag": tag,
        "model_path": model_path,
        "imgsz": imgsz,
        "conf_thres": config.TRACK_CONF,
        "video": {
            "path": source, "width": width, "height": height,
            "fps": video_fps, "total_frames": total_frames,
            "duration_s": round(total_frames / video_fps, 2),
        },
        "load_time_s": load_time_s,
        "frames_processed": frame_idx,
        "wall_elapsed_s": round(wall_elapsed, 2),
        "avg_fps": round(avg_fps, 2) if avg_fps else None,
        "track_count": len(track_stats),
        "total_rep_images": sum(t["rep_image_count"] for t in track_stats),
        "total_valid_frames_across_tracks": sum(t["valid_frame_count"] for t in track_stats),
        "confidence_distribution": conf_summary,
        "tracks": track_stats,
        "representative_image_quality_logs": rep_image_logs,
        "error": error_info,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--imgsz", type=int, required=True)
    ap.add_argument("--source", required=True)
    ap.add_argument("--output-dir", default="output_images")
    ap.add_argument("--tag", required=True)
    args = ap.parse_args()

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    summary = run_benchmark(args.model, args.imgsz, args.source, args.output_dir, args.tag)

    result_path = Path("benchmark/results") / f"video_bench_{args.tag}.json"
    result_path.parent.mkdir(parents=True, exist_ok=True)
    with open(result_path, "w") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2, default=str)

    brief = {k: v for k, v in summary.items() if k not in ("tracks", "representative_image_quality_logs")}
    print("\n=== 요약 ===")
    print(json.dumps(brief, ensure_ascii=False, indent=2, default=str))
    print(f"\n상세 결과 저장: {result_path}")


if __name__ == "__main__":
    main()
