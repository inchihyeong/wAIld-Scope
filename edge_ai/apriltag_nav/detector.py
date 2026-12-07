"""AprilTag 탐지 + 3D pose 추정.

프레임(numpy 배열)만 받아서 관측 결과를 돌려준다 — 카메라를 직접 열지 않으므로
단독 실행이든, 다른 루프가 읽은 프레임을 넘겨주든 그대로 쓸 수 있다.

좌표계는 OpenCV 카메라 좌표계를 그대로 쓴다 (명세서 §3):
    z = 전방(렌즈가 보는 방향), x = 오른쪽, y = 아래쪽
"""

import math
from dataclasses import dataclass

import cv2
import numpy as np
from pupil_apriltags import Detector

from apriltag_nav import config


@dataclass
class TagObservation:
    tag_id: int
    corners: np.ndarray          # (4,2) 이미지 좌표
    center: tuple[float, float]
    decision_margin: float = 0.0  # 디코딩 신뢰도. 낮으면 오인식 의심

    # pose 추정 실패 시 전부 None (태그는 보이지만 거리를 모르는 상태).
    # 0이 아니라 None인 이유: 0으로 두면 받는 쪽이 "거리 0 = 도착"으로 오해한다.
    x_m: float | None = None          # 좌우 편향. +면 태그가 오른쪽
    y_m: float | None = None          # 상하 편향. +면 태그가 아래쪽(OpenCV y축)
    z_m: float | None = None          # 전방 거리
    range_m: float | None = None      # 직선 거리 |t|
    bearing_deg: float | None = None  # 방위각 atan2(x, z). +면 오른쪽
    elevation_deg: float | None = None  # 고도각 atan2(-y, z). +면 위쪽
    rotation_deg: tuple[float, float, float] | None = None  # 태그 자세 (x=pitch, y=yaw, z=roll)
    pose_R: np.ndarray | None = None
    pose_t: np.ndarray | None = None

    @property
    def pose_valid(self) -> bool:
        return self.z_m is not None

    @property
    def horizontal_offset_ratio(self) -> float:
        """화면 가로 중심 대비 정규화 편차(-1.0~1.0, +면 오른쪽).

        pose 추정에 실패해도 항상 계산된다 — 거리는 몰라도 방향은 알 수 있다.
        """
        half = config.FRAME_WIDTH / 2
        return (self.center[0] - half) / half


def _camera_matrix() -> np.ndarray:
    fx, fy, cx, cy = config.CAMERA_PARAMS
    return np.array([[fx, 0, cx], [0, fy, cy], [0, 0, 1.0]])


# 태그 자체 좌표계의 네 모서리. pupil_apriltags가 돌려주는 corners 순서와 대응시킨다.
# 축은 카메라와 같은 방향(x 오른쪽, y 아래쪽)이라, 태그를 정면으로 마주 보면 회전이
# 항등에 가깝고 t가 곧 카메라 기준 태그 중심 좌표가 된다.
def _object_points() -> np.ndarray:
    h = config.TAG_SIZE_M / 2
    return np.array([[h, -h, 0.0], [-h, -h, 0.0], [-h, h, 0.0], [h, h, 0.0]])


class TagDetector:
    def __init__(self):
        self._detector = Detector(
            families=config.TAG_FAMILY,
            nthreads=config.DETECTOR_NTHREADS,
            quad_decimate=config.QUAD_DECIMATE,
            quad_sigma=config.QUAD_SIGMA,
            refine_edges=config.REFINE_EDGES,
            decode_sharpening=config.DECODE_SHARPENING,
        )
        self._K = _camera_matrix()
        self._dist = np.array(config.DIST_COEFFS, dtype=np.float64)
        self._objp = _object_points()

    def _estimate_pose(self, corners: np.ndarray):
        """코너 4점에서 pose를 구한다. 렌즈 왜곡을 반영한다.

        pupil_apriltags 자체 pose 추정(estimate_tag_pose=True)은 왜곡 계수를 받지 않아
        화면 가장자리에서 거리가 2% 정도 밀린다. 여기서 직접 풀면 코너 4점만 보정하는
        셈이라 비용은 사실상 없고 그 오차가 사라진다.
        """
        ok, rvec, tvec = cv2.solvePnP(
            self._objp, np.asarray(corners, dtype=np.float64), self._K, self._dist
        )
        if not ok:
            return None, None
        return cv2.Rodrigues(rvec)[0], tvec

    def detect(self, gray: np.ndarray) -> list[TagObservation]:
        """그레이스케일 프레임에서 태그를 찾아 관측 목록을 반환한다."""
        results = self._detector.detect(gray, estimate_tag_pose=False)

        observations = []
        for r in results:
            # 신뢰도가 낮은 검출은 벽·무늬에서 생긴 오인식일 가능성이 높다. 엉뚱한 ID가
            # 붙어서 나오므로 여기서 버리지 않으면 그대로 보고돼 버린다.
            if r.decision_margin < config.MIN_DECISION_MARGIN:
                continue

            obs = TagObservation(
                tag_id=int(r.tag_id),
                corners=r.corners,
                center=(float(r.center[0]), float(r.center[1])),
                decision_margin=float(r.decision_margin),
            )

            # 거리가 비현실적으로 멀면 오차가 큰 값이므로 pose 없음으로 취급한다.
            pose_R, pose_t = self._estimate_pose(r.corners)
            if pose_R is not None:
                x, y, z = (float(pose_t[i][0]) for i in range(3))
                if 0.0 < z <= config.MAX_VALID_DISTANCE_M:
                    obs.x_m, obs.y_m, obs.z_m = x, y, z
                    obs.range_m = math.sqrt(x * x + y * y + z * z)
                    obs.bearing_deg = math.degrees(math.atan2(x, z))
                    obs.elevation_deg = math.degrees(math.atan2(-y, z))
                    # RQDecomp3x3의 오일러각(도) — 카메라 축 기준 태그의 기울기.
                    # 정면으로 마주 본 태그는 세 값이 모두 0에 가깝다.
                    angles = cv2.RQDecomp3x3(pose_R)[0]
                    obs.rotation_deg = (float(angles[0]), float(angles[1]), float(angles[2]))
                    obs.pose_R = pose_R
                    obs.pose_t = pose_t

            observations.append(obs)

        return observations
