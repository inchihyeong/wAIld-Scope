"""통합 실행기 안에서 도는 MJPEG 미리보기 서버.

**왜 파이프라인 안에 넣었나.** 젯슨에 USB 카메라가 하나뿐이고 한 프로세스만 그 장치를
열 수 있다. `tools/live_detect_stream.py`처럼 카메라를 따로 여는 별도 프로세스(=별도
systemd 유닛)를 띄우면 운영 파이프라인이 카메라를 못 열고 죽는다. 그래서 이미 카메라를
쥔 combined_main.py가 자기 프레임을 그대로 내보내는 구조로 만들었다.

**비용을 안 내는 조건.** 보는 사람이 없으면 아무 일도 하지 않는다 — `has_clients()`가
False면 호출부가 주석 그리기·publish를 아예 건너뛰므로 추론 FPS에 영향이 없다.
클라이언트가 붙으면 STREAM_MAX_FPS로 인코딩 빈도를 제한하고 STREAM_WIDTH로 축소해
1080p 원본을 매 프레임 JPEG로 굽는 비용을 피한다.

    http://<젯슨 IP>:8090/         브라우저에서 보는 페이지
    http://<젯슨 IP>:8090/stream   MJPEG 스트림 (multipart/x-mixed-replace)
    http://<젯슨 IP>:8090/healthz  프레임 수·클라이언트 수 JSON
"""

import json
import logging
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import cv2

from pipeline import config

logger = logging.getLogger(__name__)

BOUNDARY = "frame"


def _build_page() -> bytes:
    """헤더 문구를 실제 설정값에서 만든다.

    문구를 하드코딩하면 설정을 고칠 때 조용히 거짓말이 된다 — 실제로 박스 색을 빨강에서
    형광 분홍으로 바꿨을 때 이 페이지만 "빨간 박스"로 남아 있었다. 그래서 범례 색은
    config.STREAM_BOX_COLOR에서, 전송 지연은 MAX_LOST_FRAMES에서 직접 계산한다.
    """
    b, g, r = config.STREAM_BOX_COLOR          # OpenCV는 BGR, CSS는 RGB다
    box_css = "#%02X%02X%02X" % (r, g, b)
    end_s = config.MAX_LOST_FRAMES / config.TRACK_END_FPS_REFERENCE

    return f"""<!doctype html>
<html><head><meta charset="utf-8"><title>WildScope Edge 미리보기</title>
<!-- viewport가 없으면 iOS 사파리가 데스크톱 폭(980px)으로 렌더링해서 아이폰에서
     화면이 축소돼 보인다. 이 미리보기는 폰으로 보는 용도라 반드시 필요하다. -->
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>
 body{{margin:0;background:#111;color:#eee;font-family:system-ui,sans-serif}}
 header{{padding:8px 14px;background:#1c1c1c;line-height:1.6}}
 .row1{{font-size:14px;display:flex;flex-wrap:wrap;gap:6px 14px;align-items:baseline}}
 .row2{{font-size:12px;color:#999}}
 .sw{{display:inline-block;width:10px;height:10px;border-radius:2px;
      vertical-align:baseline;margin-right:4px}}
 #clock{{margin-left:auto;font-variant-numeric:tabular-nums;color:#8fd}}
 img{{display:block;width:100%;height:auto}}
 code{{color:#8fd}}
</style></head>
<body><header>
 <div class="row1">
  <b>WildScope Edge</b>
  <span><i class="sw" style="background:{box_css}"></i>야생동물</span>
  <span><i class="sw" style="background:#0f0"></i>AprilTag</span>
  <code>/stream</code>
  <span id="clock">--:--:--</span>
 </div>
 <div class="row2">
  동물이 보이는 동안에는 보내지 않아요. 화면에서 사라지고
  약 {end_s:.0f}초 뒤에 사진 한 장을 보내요. &nbsp;·&nbsp;
  카메라 {config.DEVICE_ID}
 </div>
</header>
<img src="/stream" alt="stream">
<script>
// 보는 사람의 기기 시계를 KST로 찍는다. 젯슨 컨테이너는 UTC로 돌아서 서버 시각을
// 그대로 내보내면 대시보드(+09:00)와 9시간 어긋나 보인다.
const el = document.getElementById('clock');
// hourCycle:'h23'을 명시한다. ko-KR에 hour12:false만 주면 엔진에 따라 h24가 골라져
// 자정이 00:00:00이 아니라 24:00:00으로 찍힌다.
const fmt = new Intl.DateTimeFormat('ko-KR', {{timeZone: 'Asia/Seoul', hourCycle: 'h23',
  hour: '2-digit', minute: '2-digit', second: '2-digit'}});
(function tick() {{
  el.textContent = 'KST ' + fmt.format(new Date());
  setTimeout(tick, 1000 - (Date.now() % 1000));   // 초 경계에 맞춰 갱신
}})();
</script>
</body></html>
""".encode("utf-8")


_PAGE = _build_page()


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"

    def do_GET(self):
        hub = self.server.hub
        if self.path in ("/", "/index.html"):
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(_PAGE)))
            self.end_headers()
            self.wfile.write(_PAGE)
            return

        if self.path == "/healthz":
            body = json.dumps(hub.stats()).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        if self.path != "/stream":
            self.send_response(404)
            self.end_headers()
            return

        self.send_response(200)
        self.send_header("Cache-Control", "no-store, no-cache, must-revalidate")
        self.send_header("Pragma", "no-cache")
        self.send_header("Content-Type",
                         f"multipart/x-mixed-replace; boundary={BOUNDARY}")
        self.end_headers()

        hub.client_joined()
        last_seq = -1
        try:
            while not hub.stopped:
                jpg, seq = hub.wait_for_frame(last_seq, timeout=5.0)
                if jpg is None:
                    continue  # 아직 프레임이 없거나 타임아웃 — 연결은 유지한다
                last_seq = seq
                self.wfile.write(f"--{BOUNDARY}\r\n".encode())
                self.wfile.write(b"Content-Type: image/jpeg\r\n")
                self.wfile.write(f"Content-Length: {len(jpg)}\r\n\r\n".encode())
                self.wfile.write(jpg)
                self.wfile.write(b"\r\n")
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass  # 브라우저가 탭을 닫으면 정상적으로 여기로 온다
        finally:
            hub.client_left()

    def log_message(self, fmt, *args):
        pass  # 접속마다 stderr를 더럽히지 않는다 (운영 로그와 섞이면 읽기 어렵다)


class PreviewServer:
    """최신 프레임 1장만 들고 있는 MJPEG 허브.

    프레임을 큐에 쌓지 않는다 — 미리보기는 "지금 무엇이 보이는가"만 중요하고, 쌓으면
    느린 클라이언트 때문에 메모리가 늘고 화면이 과거로 밀린다.
    """

    def __init__(self, port: int = 8090, width: int = 960, quality: int = 70,
                 max_fps: float = 10.0):
        self._port = port
        self._width = width
        self._quality = quality
        self._min_interval = 1.0 / max_fps if max_fps > 0 else 0.0

        self._lock = threading.Condition()
        self._jpg: bytes | None = None
        self._seq = 0
        self._clients = 0
        self._published = 0
        self._last_encode = 0.0
        self.stopped = False

        self._server = ThreadingHTTPServer(("0.0.0.0", port), _Handler)
        self._server.hub = self
        self._server.daemon_threads = True
        self._thread = threading.Thread(target=self._server.serve_forever,
                                        name="preview-server", daemon=True)
        self._thread.start()
        logger.info("미리보기 스트리밍 시작: http://<젯슨 IP>:%d/ (관전자 없으면 비용 0)", port)

    # ── 호출부(추론 루프)가 쓰는 API ──────────────────────────
    def has_clients(self) -> bool:
        """보는 사람이 없으면 호출부가 주석 그리기 자체를 건너뛰게 한다."""
        return self._clients > 0

    def due(self) -> bool:
        """max_fps 간격이 지났는지. 추론 루프보다 느리게 인코딩해 CPU를 아낀다."""
        return (time.monotonic() - self._last_encode) >= self._min_interval

    def publish(self, frame):
        """주석이 그려진 프레임을 최신 프레임으로 교체한다."""
        if self._clients <= 0 or not self.due():
            return
        self._last_encode = time.monotonic()
        h, w = frame.shape[:2]
        if self._width and w > self._width:
            frame = cv2.resize(frame, (self._width, int(h * self._width / w)))
        ok, buf = cv2.imencode(".jpg", frame, [int(cv2.IMWRITE_JPEG_QUALITY), self._quality])
        if not ok:
            return
        with self._lock:
            self._jpg = buf.tobytes()
            self._seq += 1
            self._published += 1
            self._lock.notify_all()

    # ── 핸들러 스레드가 쓰는 API ──────────────────────────────
    def wait_for_frame(self, last_seq: int, timeout: float = 5.0):
        with self._lock:
            if self._seq == last_seq:
                self._lock.wait(timeout)
            if self._jpg is None or self._seq == last_seq:
                return None, last_seq
            return self._jpg, self._seq

    def client_joined(self):
        self._clients += 1
        logger.info("미리보기 접속 (현재 %d명)", self._clients)

    def client_left(self):
        self._clients = max(0, self._clients - 1)
        logger.info("미리보기 종료 (현재 %d명)", self._clients)

    def stats(self) -> dict:
        return {"clients": self._clients, "published": self._published,
                "port": self._port, "width": self._width}

    def close(self):
        self.stopped = True
        with self._lock:
            self._lock.notify_all()
        try:
            self._server.shutdown()
            self._server.server_close()
        except Exception:
            pass
