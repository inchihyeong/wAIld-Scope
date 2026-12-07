"""디버그 시각화 (태그 테두리, ID, 좌표, 3D 축)."""

import cv2
import numpy as np

from apriltag_nav import config
from apriltag_nav.detector import TagObservation

_GREEN = (0, 255, 0)
_RED = (0, 0, 255)
_YELLOW = (0, 255, 255)
_CYAN = (255, 255, 0)

_AXIS_LENGTH_M = 0.1
_AXIS_3D = np.float32([
    [0, 0, 0],
    [_AXIS_LENGTH_M, 0, 0],
    [0, _AXIS_LENGTH_M, 0],
    [0, 0, -_AXIS_LENGTH_M],  # Z축이 태그 정면으로 튀어나오게
])


def _camera_matrix() -> np.ndarray:
    fx, fy, cx, cy = config.CAMERA_PARAMS
    return np.array([[fx, 0, cx], [0, fy, cy], [0, 0, 1]], dtype=np.float32)


_CAMERA_MATRIX = _camera_matrix()
_DIST_COEFFS = np.zeros((4, 1))


def _draw_axis(img: np.ndarray, obs: TagObservation):
    rvec, _ = cv2.Rodrigues(obs.pose_R)
    imgpts, _ = cv2.projectPoints(_AXIS_3D, rvec, obs.pose_t, _CAMERA_MATRIX, _DIST_COEFFS)
    imgpts = imgpts.astype(int)
    origin = tuple(imgpts[0].ravel())
    cv2.line(img, origin, tuple(imgpts[1].ravel()), _RED, 3)    # X - Red
    cv2.line(img, origin, tuple(imgpts[2].ravel()), _GREEN, 3)  # Y - Green
    cv2.line(img, origin, tuple(imgpts[3].ravel()), (255, 0, 0), 3)  # Z - Blue


def draw(frame: np.ndarray, observations: list[TagObservation],
         target: TagObservation | None = None,
         center_line: bool = True) -> np.ndarray:
    """태그를 그린다. target은 제어 포즈로 발행 중인 태그 — 하나만 발행하는 계약이라
    어느 것이 선택됐는지 눈으로 확인할 수 있어야 한다.

    center_line은 정렬 확인용 세로 기준선이다. 캘리브레이션·디버그 도구에서는 켜두지만,
    미리보기 스트리밍에서는 화면 한가운데를 가로지르는 회색 줄로만 보여서 끈다.
    """
    annotated = frame.copy()
    h, w = annotated.shape[:2]

    # 화면 중심선 — 태그가 정면에서 얼마나 벗어났는지 눈으로 보기 위한 기준
    if center_line:
        cv2.line(annotated, (w // 2, 0), (w // 2, h), (80, 80, 80), 1)

    for obs in observations:
        is_target = target is not None and obs is target
        pts = [(int(x), int(y)) for x, y in obs.corners]
        box_color = _GREEN if obs.pose_valid else _RED
        for i in range(4):
            cv2.line(annotated, pts[i], pts[(i + 1) % 4], box_color, 4 if is_target else 2)
        cv2.circle(annotated, (int(obs.center[0]), int(obs.center[1])), 5, _RED, -1)

        label_x, label_y = pts[0]
        cv2.putText(annotated, f"ID:{obs.tag_id}{' [SENT]' if is_target else ''}",
                    (label_x, label_y - 40), cv2.FONT_HERSHEY_SIMPLEX, 0.6, box_color, 2)

        if obs.pose_valid:
            _draw_axis(annotated, obs)
            cv2.putText(annotated, f"Z:{obs.z_m:.2f}m X:{obs.x_m:+.2f}m", (label_x, label_y - 22),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.5, _CYAN, 2)
            cv2.putText(annotated, f"bear:{obs.bearing_deg:+.1f} elev:{obs.elevation_deg:+.1f}",
                        (label_x, label_y - 5), cv2.FONT_HERSHEY_SIMPLEX, 0.5, _CYAN, 2)
        else:
            # 태그는 보이지만 거리를 모르는 상태. 방향(화면상 편차)만 표시한다.
            cv2.putText(annotated, f"no pose (off {obs.horizontal_offset_ratio:+.2f})",
                        (label_x, label_y - 5), cv2.FONT_HERSHEY_SIMPLEX, 0.5, _RED, 2)

    cv2.putText(annotated, f"tags: {len(observations)}", (20, 40),
                cv2.FONT_HERSHEY_SIMPLEX, 0.8, _YELLOW if observations else (150, 150, 150), 2)

    if not config.CAMERA_CALIBRATED:
        cv2.putText(annotated, "! CAMERA NOT CALIBRATED - distances unreliable", (20, h - 20),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.6, _RED, 2)

    return annotated
