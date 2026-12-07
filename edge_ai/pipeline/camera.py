"""Phase 1 — 카메라 자동 시작 및 재연결.

카메라가 아직 안 붙어 있거나 순간적으로 끊겨도 파이프라인 전체가 죽지 않도록,
연결 재시도와 프레임 유실 시 재연결을 여기서 전담한다.
"""

import logging
import time

import cv2

from pipeline import config

logger = logging.getLogger(__name__)


def open_camera(index: int = config.CAMERA_INDEX) -> cv2.VideoCapture:
    """카메라가 열릴 때까지 재시도하고, 열리면 해상도/FPS를 설정해 반환한다."""
    cap = cv2.VideoCapture(index)
    while not cap.isOpened():
        logger.warning(
            "카메라(index=%s) 열기 실패, %.1fs 후 재시도", index, config.CAMERA_RETRY_INTERVAL_S
        )
        cap.release()
        time.sleep(config.CAMERA_RETRY_INTERVAL_S)
        cap = cv2.VideoCapture(index)

    cap.set(cv2.CAP_PROP_FOURCC, cv2.VideoWriter_fourcc(*"MJPG"))
    cap.set(cv2.CAP_PROP_FRAME_WIDTH, config.CAMERA_WIDTH)
    cap.set(cv2.CAP_PROP_FRAME_HEIGHT, config.CAMERA_HEIGHT)
    cap.set(cv2.CAP_PROP_FPS, config.CAMERA_FPS)
    logger.info("카메라 연결됨 (index=%s)", index)
    return cap


class CameraStream:
    """프레임을 읽어주는 래퍼. 연속 실패가 임계치를 넘으면 자동 재연결한다."""

    def __init__(self, index: int = config.CAMERA_INDEX):
        self.index = index
        self.cap = open_camera(index)
        self.consecutive_failures = 0
        self.reconnect_count = 0

    def read(self):
        """(ok, frame)을 반환한다. ok=False면 frame은 None."""
        ok, frame = self.cap.read()
        if not ok:
            self.consecutive_failures += 1
            logger.warning("프레임 읽기 실패 (%d회 연속)", self.consecutive_failures)
            if self.consecutive_failures >= config.CAMERA_MAX_CONSECUTIVE_FAILURES:
                self._reconnect()
            return False, None

        self.consecutive_failures = 0
        return True, frame

    def _reconnect(self):
        logger.warning("연속 실패 임계치(%d) 초과 → 카메라 재연결 시도", config.CAMERA_MAX_CONSECUTIVE_FAILURES)
        self.cap.release()
        self.cap = open_camera(self.index)
        self.reconnect_count += 1
        self.consecutive_failures = 0

    def frames(self):
        """유효한 프레임만 계속 yield하는 무한 제너레이터. 실패 프레임은 내부에서 흡수."""
        while True:
            ok, frame = self.read()
            if not ok:
                time.sleep(0.05)
                continue
            yield frame

    def release(self):
        self.cap.release()


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    print("카메라 스트림 단독 테스트 시작 (Ctrl+C로 종료)")
    stream = CameraStream()
    n, t0 = 0, time.time()
    try:
        for frame in stream.frames():
            n += 1
            if n % 30 == 0:
                elapsed = time.time() - t0
                print(
                    f"[{n}프레임] 실측 FPS={n / elapsed:.1f} shape={frame.shape} "
                    f"reconnect={stream.reconnect_count}"
                )
    except KeyboardInterrupt:
        elapsed = time.time() - t0
        print(f"\n종료: 총 {n}프레임, {elapsed:.1f}s, 재연결 {stream.reconnect_count}회")
    finally:
        stream.release()
