"""전체 파이프라인 조립.

카메라 -> 탐지+추적 -> 프레임마다 crop 후보 축적 -> track 종료 시
대표 이미지 선별 -> 업로드 + 전송까지 한 번에 돌린다. 각 Phase 모듈은 단독으로도
테스트 가능하지만(각 pipeline/*.py를 `python3 -m pipeline.<모듈>`로 실행), 실제
운영은 이 스크립트로 실행한다.
"""

import argparse
import logging
from collections import defaultdict
from datetime import datetime, timedelta, timezone

import cv2
from ultralytics import YOLO

from pipeline import config
from pipeline.camera import CameraStream
from pipeline.cropper import CropCandidate, make_candidate
from pipeline.http_sender import HttpDetectionSender
from pipeline.quality import select_representative_images
from pipeline.sender import ObservationSender
from pipeline.tracker import Track, TrackManager, track_frame
from pipeline.uploader import LocalMockUploader

logger = logging.getLogger(__name__)

KST = timezone(timedelta(hours=9))


def now_kst() -> datetime:
    """프레임 촬영 시각. **반드시 오프셋이 붙은 datetime 이어야 한다.**

    이 값이 detection-event 의 `captured_at` 이 되는데, 수집 서버는 오프셋 포함
    RFC3339 를 요구한다. `datetime.now()` 로 naive 를 만들면 컨테이너의 TZ 가 그대로
    묻어나온다 — 젯슨 컨테이너는 UTC 로 돌기 때문에 KST 벽시계와 9시간 어긋난 값이
    오프셋 없이 나가고, 받는 쪽이 어느 타임존으로 읽느냐에 따라 조용히 틀어진다.
    (2026-08-06 실측: `captured_at` 이 `2026-08-06T08:59:50.052` 로 나갔고 같은
    관측의 `first_seen_at` 은 `17:59:49.645+09:00` 이었다.)

    combined_main.py 도 이 함수를 쓴다 — 실운영 진입점이 그쪽이라 여기만 고치면
    아무 소용이 없다.
    """
    return datetime.now(KST)


def process_ended_track(
    track: Track,
    candidates_by_track: dict[int, list[CropCandidate]],
    sender: ObservationSender,
) -> None:
    """track 종료 시 후보 crop들에서 대표 이미지를 뽑아 전송한다."""
    candidates = candidates_by_track.pop(track.track_id, [])

    reason = track.reject_reason()
    if reason is not None:
        logger.info(
            "track %d: 오탐으로 판단 -> 전송 생략 (%s / valid=%d/%d, %.2fs, avg_conf=%.3f)",
            track.track_id, reason, track.valid_frame_count, track.frame_count,
            track.duration_s, track.average_confidence,
        )
        return

    reps, quality_status = select_representative_images(track.track_id, candidates)
    if quality_status == "REJECTED":
        # 관측은 이미지 1장 이상이 필수다(§4.2). 쓸 만한 이미지가 없으면 발행하지 않는다.
        # 이전 계약의 processing_status="REJECTED_NO_VALID_IMAGE"로 알리는 경로는 없어졌다.
        logger.info("track %d: 품질 기준을 넘는 대표 이미지가 없어 발행 생략", track.track_id)
        return

    payload = sender.send(track, reps)
    logger.info(
        "track %d 종료 처리 완료: 발행=%s 대표이미지=%d장",
        track.track_id, "성공" if payload else "보류(로컬 보존)", len(reps),
    )


def _file_frames(path: str):
    """영상 파일을 처음부터 끝까지 재생하는 유한 제너레이터. 카메라와 달리 EOF에서 멈춘다
    (재연결 재시도 없음) — 실시간 카메라 로직(camera.py)은 건드리지 않는다."""
    cap = cv2.VideoCapture(path)
    if not cap.isOpened():
        raise RuntimeError(f"영상을 열 수 없음: {path}")
    try:
        while True:
            ok, frame = cap.read()
            if not ok:
                break
            yield frame
    finally:
        cap.release()


def run(source: str | None = None, relay: bool = False):
    """source가 None이면 실시간 카메라, 파일 경로면 그 영상을 한 번 재생하고 끝낸다.

    relay=True면 트랙 종료 시 대표 이미지를 detection-event(multipart/form-data)로
    Pi에 전송한다(실운영). 젯슨은 image/event_id/device_id/captured_at/detection_confidence
    만 보내고, 온습도·GPS는 Pi가 주입한다. False면 crop을 로컬에 저장하고 전송하지 않으므로,
    Pi 없이도 탐지·추적·품질 선별을 검증할 수 있다.
    """
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    logger.info("모델 로드: %s", config.DETECTOR_ENGINE_PATH)
    model = YOLO(config.DETECTOR_ENGINE_PATH, task="detect")

    is_live = source is None
    stream = CameraStream() if is_live else None
    frame_iter = stream.frames() if is_live else _file_frames(source)

    tracker_mgr = TrackManager()
    if relay:
        # 젯슨 → Pi 릴레이 → collector. 전송·재시도는 jetson_sender의 디스크 스풀이 담당한다.
        sender = HttpDetectionSender(device_id=config.DEVICE_ID)
    else:
        # Pi 없이 파이프라인만 돌릴 때. crop은 로컬에 저장하고 전송하지 않는다.
        sender = ObservationSender(uploader=LocalMockUploader(), publisher=None)

    # track_id별로 track이 살아있는 동안의 crop 후보(Phase4 결과물)를 계속 쌓아둔다.
    candidates_by_track: dict[int, list[CropCandidate]] = defaultdict(list)

    logger.info("파이프라인 시작 (device_id=%s, source=%s)", config.DEVICE_ID, source or "camera")
    try:
        for frame in frame_iter:
            tracked = track_frame(model, frame, imgsz=config.DETECTOR_IMGSZ)

            captured_at = now_kst()
            for track_id, det in tracked:
                cand = make_candidate(frame, det.xyxy, det.confidence, captured_at=captured_at)
                if cand is not None:
                    candidates_by_track[track_id].append(cand)

            for track in tracker_mgr.update(tracked):
                process_ended_track(track, candidates_by_track, sender)

    except KeyboardInterrupt:
        logger.info("종료 신호 수신 -> 살아있는 track 강제 종료 처리")
    else:
        # 파일 모드는 KeyboardInterrupt 없이 EOF로 루프가 정상 종료되므로 여기서도 마무리한다.
        if not is_live:
            logger.info("영상 재생 종료(EOF) -> 살아있는 track 강제 종료 처리")
    finally:
        for track in tracker_mgr.end_all():
            process_ended_track(track, candidates_by_track, sender)
        if isinstance(sender, HttpDetectionSender):
            # 남은 detection-event를 잠깐 더 전송하도록 기다린다(못 비워도 스풀에 남아 유실 없음).
            sender.drain()
        if is_live:
            stream.release()
        logger.info("파이프라인 종료")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", default=None, help="영상 파일 경로. 생략하면 실시간 카메라를 쓴다.")
    ap.add_argument("--relay", action="store_true",
                    help="트랙 대표 이미지를 detection-event(multipart)로 Pi에 전송한다 "
                         "(대상: PI_HOST 환경변수, 기본 192.168.50.1:8080)")
    args = ap.parse_args()
    run(source=args.source, relay=args.relay)
