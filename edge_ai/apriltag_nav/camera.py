"""카메라 열기. main.py와 calibrate.py가 같은 방식으로 열어야 해서 한 곳에 둔다.

내부 파라미터는 해상도에 비례하므로, 캘리브레이션과 실행이 다른 해상도로 돌면
거리가 전부 틀린다. 그 실수를 막으려고 해상도 설정도 여기서 한다.
"""

import logging
import sys

import cv2

from apriltag_nav import config

logger = logging.getLogger(__name__)

def _fourcc_str(value: float) -> str:
    return "".join(chr((int(value) >> (8 * i)) & 0xFF) for i in range(4))


def _camera_backend() -> int:
    """카메라 백엔드를 **명시적으로** 고른다. 자동 선택에 맡기면 안 된다.

    - Linux/젯슨: V4L2. 그냥 열면 OpenCV가 GStreamer를 잡는데, GStreamer는
      CAP_PROP_FOURCC를 "unhandled property"로 무시해서 MJPG 협상이 안 되고
      5fps로 떨어진다 (젯슨 실측).
    - Windows: DirectShow. 기본 백엔드(MSMF)는 Brio를 여는 데 23.5초가 걸려
      (DSHOW는 0.6초) 프로그램이 멈춘 것처럼 보인다.
    """
    if sys.platform == "win32":
        return cv2.CAP_DSHOW
    if sys.platform.startswith("linux"):
        return cv2.CAP_V4L2
    return cv2.CAP_ANY


def open_capture(source: str | int):
    """영상 소스를 열고 config 해상도와 MJPG를 요청한다."""
    if isinstance(source, int):
        cap = cv2.VideoCapture(source, _camera_backend())
    else:
        cap = cv2.VideoCapture(source)
    if not cap.isOpened():
        raise RuntimeError(f"영상 소스를 열 수 없음: {source}")

    if isinstance(source, int):
        # !! 순서 주의 — fourcc를 해상도 앞뒤로 두 번 넣는다 !!
        # 백엔드마다 반영되는 순서가 반대다. DSHOW는 해상도 뒤에 넣어야 먹고, V4L2는
        # 앞에 넣어야 먹는다. 한쪽 순서만 쓰면 다른 플랫폼에서 조용히 무압축으로
        # 협상돼 5fps로 떨어진다 (실측: DSHOW/V4L2 각각 30fps vs 5fps로 갈렸다).
        mjpg = cv2.VideoWriter_fourcc(*"MJPG")
        cap.set(cv2.CAP_PROP_FOURCC, mjpg)
        cap.set(cv2.CAP_PROP_FRAME_WIDTH, config.FRAME_WIDTH)
        cap.set(cv2.CAP_PROP_FRAME_HEIGHT, config.FRAME_HEIGHT)
        cap.set(cv2.CAP_PROP_FOURCC, mjpg)

        # 되읽은 fourcc로는 판정하지 않는다. 양방향으로 틀린 사례를 둘 다 봤다 —
        # V4L2가 실제 5fps인데 MJPG로 보고했고, 노트북 내장캠은 28fps인데 YUY2로
        # 보고했다. 진단용으로만 남기고, 실제 판정은 main.py의 실측 fps가 한다.
        logger.info("카메라 협상 결과: fourcc=%s (되읽기 값은 참고용)",
                    _fourcc_str(cap.get(cv2.CAP_PROP_FOURCC)))
    return cap


def warn_if_resolution_differs(frame_w: int, frame_h: int) -> bool:
    """실제 프레임 크기가 config와 다르면 경고한다.

    카메라가 요청 해상도를 조용히 거부하는 일이 흔하고, 그 상태로는 CAMERA_PARAMS가
    맞지 않아 거리·각도가 전부 틀린다.
    """
    if (frame_w, frame_h) == (config.FRAME_WIDTH, config.FRAME_HEIGHT):
        return True
    logger.error(
        "실제 프레임 %dx%d 이 config(%dx%d)와 다르다 — CAMERA_PARAMS가 맞지 않아 "
        "거리·각도가 틀린다. config를 실제 해상도에 맞추거나 그 해상도에서 재캘리브레이션할 것.",
        frame_w, frame_h, config.FRAME_WIDTH, config.FRAME_HEIGHT,
    )
    return False
