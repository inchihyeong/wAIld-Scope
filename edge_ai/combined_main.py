"""통합 실행기 — 한 카메라로 AprilTag 인식과 야생동물 탐지를 함께 돌린다.

**왜 합쳤나.** 젯슨에 USB 카메라가 하나뿐이고, 실측 결과 한 프로세스만 그 장치를 열 수
있다(두 번째 프로세스는 열기 실패, `/dev/video1`은 별도 스트림이 아니다). 두 기능을 각각
프로세스로 띄우면 카메라를 서로 뺏는다. systemd 유닛이 하나뿐인 것도 이 때문이다.

**왜 전환이 아니라 합치기인가.** 프로세스를 번갈아 띄우면 전환마다 TensorRT 엔진을 다시
올려야 한다(실측 3.88초). 같은 프레임에 둘 다 돌린 실측이 43.7ms(22.9fps)이고 경합은
4.6ms에 불과해서, 합치는 편이 훨씬 싸다.

**둘 다 상시 동작한다.** 예전에는 차량 정차 신호를 받아 정차 중에만 YOLO를 돌렸지만,
그 게이팅은 제거됐다 — 이동형 플랫폼에서 주행 중 관측을 놓치는 손실이 더 크다.

    python3 combined_main.py --relay              # 실운영 (Pi로 전송)
    python3 combined_main.py                      # 전송 없이 검증
    python3 combined_main.py --source a.mp4       # 녹화 영상
    python3 combined_main.py --no-apriltag        # 야생동물만
    python3 combined_main.py --no-wildlife        # AprilTag만
"""

import argparse
import logging
import os
import sys
import time
from collections import defaultdict

import cv2

# 통합 폴더에서는 apriltag_nav가 이 파일 옆에 있어 그대로 import된다. 두 저장소를
# 따로 둔 개발 환경에서는 APRILTAG_REPO_PATH로 위치를 알려준다.
APRILTAG_PATH = os.environ.get(
    "APRILTAG_REPO_PATH", os.path.expanduser("~/apriltag-navigation")
)
if APRILTAG_PATH not in sys.path:
    sys.path.append(APRILTAG_PATH)

from pipeline import config  # noqa: E402
from pipeline.cropper import CropCandidate, make_candidate  # noqa: E402
from pipeline.http_sender import HttpDetectionSender  # noqa: E402
from pipeline.main import now_kst, process_ended_track  # noqa: E402
from pipeline.sender import ObservationSender  # noqa: E402
from pipeline.tracker import TrackManager, track_frame  # noqa: E402
from pipeline.uploader import LocalMockUploader  # noqa: E402

logger = logging.getLogger(__name__)


def _load_apriltag():
    """AprilTag 모듈을 지연 import한다. 없으면 그 기능만 끄고 계속한다."""
    try:
        from apriltag_nav.camera import open_capture, warn_if_resolution_differs
        from apriltag_nav.detector import TagDetector
        from apriltag_nav.report import build_tag_report
        from apriltag_nav.viz import draw as draw_tags
        return {
            "open_capture": open_capture,
            "warn_resolution": warn_if_resolution_differs,
            "TagDetector": TagDetector,
            "build_tag_report": build_tag_report,
            "draw_tags": draw_tags,
        }
    except ImportError as exc:
        logger.error("AprilTag 모듈을 불러올 수 없다 (APRILTAG_REPO_PATH=%s): %s — "
                     "야생동물 탐지만 돌린다", APRILTAG_PATH, exc)
        return None


def _annotate(frame, at, observations, tracked):
    """미리보기용 주석 프레임을 만든다. 관전자가 있을 때만 호출된다.

    AprilTag는 apriltag_nav.viz.draw를 그대로 쓰고(태그 테두리·ID·거리·3D축), 야생동물은
    track_id와 신뢰도를 붙인 박스로 그린다(색·두께는 config.STREAM_BOX_*). 탐지 결과
    자체는 건드리지 않는다 — 주석은 사본에만 그린다.

    center_line=False: viz.draw의 정렬 기준선은 디버그 도구에서만 쓸모가 있고,
    미리보기 화면에서는 한가운데를 세로로 가르는 회색 줄로만 보인다.
    """
    if at is not None and observations is not None:
        annotated = at["draw_tags"](frame, observations, center_line=False)
    else:
        annotated = frame.copy()

    for track_id, det in (tracked or []):
        x1, y1, x2, y2 = (int(round(v)) for v in det.xyxy)
        cv2.rectangle(annotated, (x1, y1), (x2, y2),
                      config.STREAM_BOX_COLOR, config.STREAM_BOX_THICKNESS)
        label = "animal #%d %.2f" % (track_id, det.confidence)
        cv2.putText(annotated, label, (x1, max(y1 - 10, 24)),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.9,
                    config.STREAM_BOX_COLOR, config.STREAM_LABEL_THICKNESS, cv2.LINE_AA)
    return annotated


def run(source: str | int | None = None, relay: bool = False,
        use_apriltag: bool = True, use_wildlife: bool = True):
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s",
                        stream=sys.stderr)

    at = _load_apriltag() if use_apriltag else None
    use_apriltag = at is not None

    # 카메라는 AprilTag 쪽 open_capture를 쓴다. 백엔드 지정(V4L2)과 MJPG 협상 순서가
    # 들어 있어서, 그걸 안 쓰면 무압축으로 협상돼 5fps로 떨어진다.
    if at is not None:
        cap = at["open_capture"](0 if source is None else source)
    else:
        cap = cv2.VideoCapture(config.CAMERA_INDEX if source is None else source)
        if not cap.isOpened():
            raise RuntimeError(f"영상 소스를 열 수 없음: {source}")

    model = tracker_mgr = sender = None
    candidates_by_track: dict[int, list[CropCandidate]] = defaultdict(list)
    if use_wildlife:
        from ultralytics import YOLO
        logger.info("모델 로드: %s", config.DETECTOR_ENGINE_PATH)
        model = YOLO(config.DETECTOR_ENGINE_PATH, task="detect")
        tracker_mgr = TrackManager()
        # relay=True면 대표 이미지를 detection-event(multipart)로 Pi에 보낸다.
        # False면 crop을 로컬에 저장만 해서 Pi 없이도 파이프라인을 검증할 수 있다.
        sender = (HttpDetectionSender(device_id=config.DEVICE_ID) if relay
                  else ObservationSender(uploader=LocalMockUploader(), publisher=None))

    tag_detector = at["TagDetector"]() if use_apriltag else None
    tag_publisher = None
    if use_apriltag and relay:
        from apriltag_nav.publisher import MqttPublisher
        tag_publisher = MqttPublisher()

    # 미리보기 스트리밍. 카메라를 이미 이 프로세스가 쥐고 있으므로 여기서 내보낸다 —
    # 카메라를 따로 여는 별도 유닛을 띄우면 이 파이프라인이 카메라를 못 열고 죽는다.
    preview = None
    if config.STREAM_ENABLED:
        try:
            from pipeline.stream_server import PreviewServer
            preview = PreviewServer(port=config.STREAM_PORT, width=config.STREAM_WIDTH,
                                    quality=config.STREAM_QUALITY,
                                    max_fps=config.STREAM_MAX_FPS)
        except OSError as exc:
            # 포트가 이미 물려 있어도 추론은 계속해야 한다 — 미리보기는 부가 기능이다.
            logger.warning("미리보기 스트리밍을 열 수 없다 (%s) — 스트리밍 없이 계속한다", exc)

    resolution_checked = False
    frames = 0
    started_at = time.monotonic()

    logger.info("통합 실행 시작 (AprilTag=%s, 야생동물=%s, relay=%s)",
                use_apriltag, use_wildlife, relay)
    try:
        while True:
            ok, frame = cap.read()
            # naive datetime 을 쓰지 않는다 — 컨테이너 TZ(UTC)가 오프셋 없이 그대로
            # captured_at 으로 나가 받는 쪽에서 9시간 어긋난다. 사유는 now_kst() 주석 참조.
            captured_at = now_kst()
            if not ok:
                break
            frames += 1

            frame_h, frame_w = frame.shape[:2]
            if not resolution_checked and at is not None:
                resolution_checked = True
                at["warn_resolution"](frame_w, frame_h)

            observations = None
            tracked = None

            if use_apriltag:
                gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY) if frame.ndim == 3 else frame
                observations = tag_detector.detect(gray)
                # 검출된 태그를 전부 보낸다 — 어느 것을 따라갈지는 임무 맥락을 아는 Pi가
                # 고른다. 미검출 프레임도 tags: [] 로 발행한다: 메시지가 끊기는 것은
                # "태그 없음"이 아니라 "젯슨 죽음"을 뜻하고, Pi는 0.3초 침묵을 정지로
                # 처리한다.
                report = at["build_tag_report"](observations, frames, captured_at)
                if tag_publisher:
                    tag_publisher.publish_apriltag(report)

            if use_wildlife:
                tracked = track_frame(model, frame, imgsz=config.DETECTOR_IMGSZ)
                for track_id, det in tracked:
                    cand = make_candidate(frame, det.xyxy, det.confidence, captured_at=captured_at)
                    if cand is not None:
                        candidates_by_track[track_id].append(cand)
                for track in tracker_mgr.update(tracked):
                    process_ended_track(track, candidates_by_track, sender)

            # 관전자가 없으면 has_clients()가 False라 주석도 인코딩도 하지 않는다.
            if preview is not None and preview.has_clients() and preview.due():
                preview.publish(_annotate(frame, at, observations, tracked))

    except KeyboardInterrupt:
        logger.info("종료 신호 수신")
    finally:
        if use_wildlife and tracker_mgr is not None:
            for track in tracker_mgr.end_all():
                process_ended_track(track, candidates_by_track, sender)
        if isinstance(sender, HttpDetectionSender):
            sender.drain()
        cap.release()
        if preview is not None:
            preview.close()
        if tag_publisher:
            tag_publisher.close()
        elapsed = time.monotonic() - started_at
        logger.info("종료: %d프레임 / %.1f초 = %.1f fps", frames, elapsed,
                    frames / elapsed if elapsed else 0.0)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", default=None, help="영상 파일 경로. 생략하면 카메라")
    ap.add_argument("--relay", action="store_true",
                    help="Pi로 전송 (AprilTag 관측 MQTT + 야생동물 detection-event HTTP)")
    ap.add_argument("--no-apriltag", action="store_true")
    ap.add_argument("--no-wildlife", action="store_true")
    args = ap.parse_args()
    run(source=args.source, relay=args.relay,
        use_apriltag=not args.no_apriltag, use_wildlife=not args.no_wildlife)
