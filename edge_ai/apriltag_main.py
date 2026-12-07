"""AprilTag 인식 실행 진입점.

카메라 프레임에서 태그를 찾아 (1) 화면에 시각화하고 (2) 태그 관측을 Pi로 발행하고
(3) 좌표를 JSON 한 줄씩 표준출력에 남긴다. 주행 판단은 하지 않는다 — Pi의 몫이다.

    python main.py                     # 카메라 0번, 디버그 창, 발행 없음
    python main.py --mqtt              # Pi로 태그 관측 발행 (192.168.50.1:1883)
    python main.py --mqtt --no-display # 젯슨 실환경
    python main.py --source a.mp4      # 녹화 영상으로 검증
    python main.py --out tags.jsonl    # 디버그 로그를 파일로도 저장

표준출력 = 디버그 좌표 JSON, 표준에러 = 사람이 읽는 로그. Pi로 가는 계약은
MQTT `robot/edge/apriltag`이며 표준출력 형식과 다르다 (report.py 참조).
"""

import argparse
import json
import logging
import sys
import time
from datetime import datetime

import cv2

from apriltag_nav import config
from apriltag_nav.camera import open_capture, warn_if_resolution_differs
from apriltag_nav.detector import TagDetector
from apriltag_nav.report import SeqCounter, build_debug_record, build_status, build_tag_report, select_target
from apriltag_nav.viz import draw

logger = logging.getLogger(__name__)


def run(source: str | int = 0, display: bool = True, out_path: str | None = None,
        use_mqtt: bool = False):
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(message)s",
        stream=sys.stderr,  # 디버그 좌표 JSON(stdout)과 섞이지 않게
    )

    if not config.CAMERA_CALIBRATED:
        logger.warning(
            "카메라 캘리브레이션 전이다 — 태그 인식과 방향은 정상이지만 거리(z)·각도가 "
            "부정확하다. calibrate.py로 config.py의 CAMERA_PARAMS를 실측값으로 교체할 것."
        )
    cap = open_capture(source)
    detector = TagDetector()
    seq = SeqCounter()
    publisher = None
    if use_mqtt:
        from apriltag_nav.publisher import MqttPublisher
        publisher = MqttPublisher()

    out_file = open(out_path, "a", encoding="utf-8") if out_path else None
    resolution_checked = False
    last_target_id: int | None = None
    last_detected: bool | None = None
    started_at = time.monotonic()
    last_status_at = started_at
    frames = 0
    fps_warned = False

    try:
        while True:
            ok, frame = cap.read()
            captured_at = datetime.now()
            if not ok:
                break
            frames += 1

            frame_h, frame_w = frame.shape[:2]
            if not resolution_checked:
                resolution_checked = True
                warn_if_resolution_differs(frame_w, frame_h)

            # 흑백 소스(녹화 영상·이미지 시퀀스)는 이미 1채널로 들어온다
            if frame.ndim == 2:
                gray = frame
                frame = cv2.cvtColor(frame, cv2.COLOR_GRAY2BGR)  # 시각화는 컬러로 그린다
            else:
                gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)

            observations = detector.detect(gray)

            # 검출된 태그를 전부 보낸다. 태그가 없어도 tags: [] 로 반드시 발행한다 —
            # 메시지가 끊기는 것은 "태그 없음"이 아니라 "젯슨 죽음"을 뜻하고, Pi는
            # 0.3초 침묵을 정지·코스팅으로 처리한다.
            report = build_tag_report(observations, frames, captured_at)
            if publisher:
                publisher.publish_apriltag(report)

            # 아래는 전부 로컬용(디버그 로그·시각화). Pi로 가는 값에 영향을 주지 않는다.
            target = select_target(observations)

            record = build_debug_record(observations, seq.next(), captured_at,
                                        (frame_w, frame_h),
                                        target.tag_id if target else None)
            line = json.dumps(record, ensure_ascii=False)
            print(line, flush=True)
            if out_file:
                out_file.write(line + "\n")

            now = time.monotonic()
            if now - last_status_at >= config.STATUS_INTERVAL_S:
                elapsed = now - started_at
                fps = frames / elapsed if elapsed > 0 else 0.0
                if publisher:
                    publisher.publish_status(build_status(elapsed, fps, captured_at))
                if not fps_warned and fps < config.MIN_PUBLISH_HZ:
                    # 이보다 느리면 Pi의 stale 판정(0.3초 미수신 = 정지)에 걸리기 시작한다.
                    logger.error(
                        "처리 속도 %.1ffps — 계약 하한 %.0fHz 미달이다. 카메라가 무압축으로 "
                        "협상됐거나(로그 확인) QUAD_DECIMATE를 올려야 한다.",
                        fps, config.MIN_PUBLISH_HZ,
                    )
                    fps_warned = True
                last_status_at = now

            # 사람용 로그는 상태가 바뀔 때만 — 매 프레임 찍으면 읽을 수 없다.
            detected = target is not None
            target_id = target.tag_id if target else None
            if (detected, target_id) != (last_detected, last_target_id):
                if detected:
                    logger.info("최근접 태그 %d - tz=%.3fm bearing=%+.1fdeg (태그 %d개 발행)",
                                target_id, target.z_m, target.bearing_deg, len(observations))
                elif observations:
                    logger.info("태그 %d개 보이지만 pose 실패 - 거리 없이 발행",
                                len(observations))
                else:
                    logger.info("태그 없음 - tags: [] 발행")
                last_detected, last_target_id = detected, target_id

            if display:
                cv2.imshow("AprilTag", draw(frame, observations, target))
                if cv2.waitKey(1) & 0xFF == ord("q"):
                    break
    except KeyboardInterrupt:
        logger.info("종료 신호 수신")
    finally:
        cap.release()
        if out_file:
            out_file.close()
        if publisher:
            publisher.close()
        if display:
            cv2.destroyAllWindows()


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", default=0, help="영상 파일 경로. 생략하면 카메라 0번")
    ap.add_argument("--no-display", action="store_true", help="디버그 창 없이 실행 (헤드리스)")
    ap.add_argument("--out", default=None, help="디버그 좌표 JSON을 저장할 파일")
    ap.add_argument("--mqtt", action="store_true",
                    help=f"태그 관측을 Pi로 발행 ({config.MQTT_HOST}:{config.MQTT_PORT} "
                         f"{config.MQTT_TOPIC_APRILTAG})")
    args = ap.parse_args()

    source = args.source
    if isinstance(source, str) and source.isdigit():
        source = int(source)
    run(source=source, display=not args.no_display, out_path=args.out, use_mqtt=args.mqtt)
