"""AprilTag 실시간 확인 도구 — 카메라 화면과 Pi로 나가는 payload를 함께 본다.

계약 코드(`TagDetector` → `build_tag_report` → `MqttPublisher.publish_apriltag`)를
그대로 쓴다. 따라서 여기 보이는 JSON이 실운영에서 Pi가 받는 것과 같다.

    - 화면: http://<젯슨IP>:8090/  (MJPEG. 브라우저·VNC 없이 다른 PC에서도 열린다)
    - 로그: 발행하는 payload를 표준출력에 그대로 찍는다

X 창을 띄우지 않는 이유: 젯슨을 원격으로 쓰는 경우가 많고, 도커 안에서 X를 넘기려면
xhost까지 손대야 한다. 브라우저로 보는 편이 어디서든 된다.

**카메라는 한 프로세스만 열 수 있다.** 실운영 서비스를 먼저 내리고 실행할 것:

    sudo systemctl stop wildscope-edge
    docker run --rm --network host --runtime nvidia --device /dev/video0 \
      --user "$(id -u):$(id -g)" --group-add 44 -e YOLO_CONFIG_DIR=/tmp -e HOME=/tmp \
      -e PI_HOST=192.168.50.1 -v "$PWD":/workspace -w /workspace \
      wildscope:latest python3 scripts/apriltag_live.py
    sudo systemctl start wildscope-edge      # 테스트 끝나면

    --no-mqtt   발행 없이 화면만 (Pi를 건드리지 않고 인식만 볼 때)
    --port N    MJPEG 포트 (기본 8090)
"""

import argparse
import json
import logging
import os
import sys
import threading
import time
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import cv2

APRILTAG_PATH = os.environ.get(
    "APRILTAG_REPO_PATH", os.path.expanduser("~/apriltag-navigation")
)
if APRILTAG_PATH not in sys.path:
    sys.path.append(APRILTAG_PATH)

from apriltag_nav import config  # noqa: E402
from apriltag_nav.camera import open_capture  # noqa: E402
from apriltag_nav.detector import TagDetector  # noqa: E402
from apriltag_nav.report import build_tag_report, select_target  # noqa: E402
from apriltag_nav.viz import draw  # noqa: E402

logger = logging.getLogger("apriltag.live")
BOUNDARY = "frame"

# 최신 프레임 한 장만 들고 있는다. 뷰어가 느려도 인식 루프가 밀리지 않게,
# 뷰어는 항상 "지금" 프레임을 가져가고 밀린 프레임은 버린다.
_latest: dict = {"jpeg": None, "at": 0.0}
_lock = threading.Lock()


class StreamHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # 접속 로그가 payload 로그를 덮는 것을 막는다

    def do_GET(self):
        if self.path not in ("/", "/stream"):
            self.send_response(404)
            self.end_headers()
            return

        self.send_response(200)
        self.send_header("Content-Type",
                         f"multipart/x-mixed-replace; boundary={BOUNDARY}")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()

        last_sent = 0.0
        try:
            while True:
                with _lock:
                    jpeg, at = _latest["jpeg"], _latest["at"]
                if jpeg is None or at == last_sent:
                    time.sleep(0.01)
                    continue
                last_sent = at
                self.wfile.write(
                    f"--{BOUNDARY}\r\nContent-Type: image/jpeg\r\n"
                    f"Content-Length: {len(jpeg)}\r\n\r\n".encode()
                )
                self.wfile.write(jpeg)
                self.wfile.write(b"\r\n")
        except (BrokenPipeError, ConnectionResetError):
            pass  # 브라우저 탭을 닫은 것. 정상 종료다.


def _overlay(frame, report, fps, target_url):
    """화면 위에 "지금 무엇을 보내고 있는가"를 얹는다."""
    h = frame.shape[0]
    n = len(report["tags"])
    lines = [
        f"seq {report['seq']}  {fps:4.1f}fps  ->  {target_url}",
        f"tags: {n}" + ("  (empty array - Pi: searching)" if n == 0 else ""),
    ]
    for tag in report["tags"][:3]:
        if "tz" not in tag:
            # pose 실패 — 계약대로 거리·각도 키가 빠진 채로 나간다
            lines.append(f"  #{tag['id']}  (no pose - keys omitted)")
            continue
        yaw = f"  yaw {tag['yaw']:+.1f}" if "yaw" in tag else ""
        lines.append(f"  #{tag['id']}  tz {tag['tz']:.2f}m  "
                     f"bearing {tag['bearing']:+.1f}{yaw}")

    for i, line in enumerate(lines):
        y = h - 20 - (len(lines) - 1 - i) * 26
        cv2.putText(frame, line, (20, y), cv2.FONT_HERSHEY_SIMPLEX, 0.62,
                    (0, 0, 0), 4)
        cv2.putText(frame, line, (20, y), cv2.FONT_HERSHEY_SIMPLEX, 0.62,
                    (0, 255, 255) if i == 0 else (255, 255, 255), 1)
    return frame


def run(port: int, use_mqtt: bool, source, quality: int, width: int):
    logging.basicConfig(level=logging.INFO, stream=sys.stderr,
                        format="%(asctime)s %(levelname)s %(message)s")

    publisher = None
    target_url = "(발행 안 함)"
    if use_mqtt:
        from apriltag_nav.publisher import MqttPublisher
        publisher = MqttPublisher()
        target_url = f"mqtt://{config.MQTT_HOST}:{config.MQTT_PORT} {config.MQTT_TOPIC_APRILTAG}"

    cap = open_capture(source)
    detector = TagDetector()

    server = ThreadingHTTPServer(("0.0.0.0", port), StreamHandler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    logger.info("화면: http://<젯슨IP>:%d/  (Pi에서 보려면 http://192.168.50.2:%d/)",
                port, port)
    logger.info("발행 대상: %s", target_url)

    frames = 0
    fps = 0.0
    started = time.monotonic()
    last_empty_log = 0.0
    last_tag_log = 0.0

    try:
        while True:
            ok, frame = cap.read()
            captured_at = datetime.now()
            if not ok:
                logger.error("프레임을 읽지 못했다 — 카메라가 다른 프로세스에 잡혀 있나?")
                break
            frames += 1

            observations = detector.detect(
                cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY) if frame.ndim == 3 else frame
            )
            report = build_tag_report(observations, frames, captured_at)
            if publisher:
                publisher.publish_apriltag(report)

            now = time.monotonic()
            elapsed = now - started
            if elapsed > 0:
                fps = frames / elapsed

            # 로그. 태그가 보이면 payload 원문을 그대로, 없으면 2초에 한 줄만 —
            # 20Hz로 빈 배열을 찍으면 정작 봐야 할 줄이 스크롤로 사라진다.
            if observations and now - last_tag_log >= 0.25:
                print(json.dumps(report, ensure_ascii=False), flush=True)
                last_tag_log = now
            elif not observations and now - last_empty_log >= 2.0:
                print(f'{{"seq": {report["seq"]}, "tags": []}}   '
                      f'... 태그 없음 유지 ({fps:.1f}fps)', flush=True)
                last_empty_log = now

            annotated = _overlay(draw(frame, observations, select_target(observations)),
                                 report, fps, target_url)
            if width and annotated.shape[1] > width:
                scale = width / annotated.shape[1]
                annotated = cv2.resize(annotated, None, fx=scale, fy=scale)
            ok, jpg = cv2.imencode(".jpg", annotated,
                                   [cv2.IMWRITE_JPEG_QUALITY, quality])
            if ok:
                with _lock:
                    _latest["jpeg"], _latest["at"] = jpg.tobytes(), now
    except KeyboardInterrupt:
        logger.info("종료 신호 수신")
    finally:
        cap.release()
        server.shutdown()
        if publisher:
            publisher.close()
        logger.info("종료: %d프레임 / %.1f초 = %.1f fps",
                    frames, time.monotonic() - started, fps)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8090, help="MJPEG 포트 (기본 8090)")
    ap.add_argument("--no-mqtt", action="store_true", help="Pi로 발행하지 않는다")
    ap.add_argument("--source", default=None, help="영상 파일. 생략하면 카메라 0번")
    ap.add_argument("--quality", type=int, default=70, help="JPEG 품질 (기본 70)")
    ap.add_argument("--width", type=int, default=960,
                    help="스트림 가로 크기. 0이면 원본 (기본 960)")
    args = ap.parse_args()
    run(port=args.port, use_mqtt=not args.no_mqtt,
        source=0 if args.source is None else args.source,
        quality=args.quality, width=args.width)
