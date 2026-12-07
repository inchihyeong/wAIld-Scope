"""탐지 박스가 그려진 카메라 영상을 브라우저로 확인하기 위한 디버그 스트리밍 서버.

pipeline.camera.CameraStream + pipeline.detector.AnimalDetector/draw_detections를
그대로 재사용해 실제 파이프라인과 같은 탐지 결과를 MJPEG로 내보낸다. 추적/전송/저장 등
나머지 파이프라인 단계는 건드리지 않는다 — 눈으로 탐지 결과를 보기 위한 용도.

브라우저에서 http://<jetson-ip>:8080/stream 으로 접속하면 바로 보인다. Ctrl+C로 종료.
"""

import logging
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import cv2

from pipeline.camera import CameraStream
from pipeline.detector import AnimalDetector, draw_detections

logger = logging.getLogger(__name__)
BOUNDARY = "frame"


class StreamHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/stream":
            self.send_response(404)
            self.end_headers()
            self.wfile.write(b"use /stream")
            return

        self.send_response(200)
        self.send_header(
            "Content-Type", f"multipart/x-mixed-replace; boundary={BOUNDARY}"
        )
        self.end_headers()

        stream, detector = self.server.stream, self.server.detector
        try:
            for frame in stream.frames():
                dets = detector.detect(frame)
                annotated = draw_detections(frame, dets)
                ok, jpg = cv2.imencode(".jpg", annotated, [cv2.IMWRITE_JPEG_QUALITY, 80])
                if not ok:
                    continue
                chunk = jpg.tobytes()
                self.wfile.write(f"--{BOUNDARY}\r\n".encode())
                self.wfile.write(b"Content-Type: image/jpeg\r\n")
                self.wfile.write(f"Content-Length: {len(chunk)}\r\n\r\n".encode())
                self.wfile.write(chunk)
                self.wfile.write(b"\r\n")
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, fmt, *args):
        pass


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    detector = AnimalDetector()
    stream = CameraStream()

    server = ThreadingHTTPServer(("0.0.0.0", 8080), StreamHandler)
    server.stream = stream
    server.detector = detector
    logger.info("탐지 스트리밍 시작: http://<jetson-ip>:8080/stream (Ctrl+C 종료)")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        stream.release()


if __name__ == "__main__":
    main()
