"""관측 결과 -> 보고 메시지(JSON) 변환.

두 가지 형식을 만든다. 용도가 다르므로 섞지 말 것.

1. build_tag_report() — **Pi로 보내는 실제 계약**.
   젯슨→파이 AprilTag 계약 §2 (`robot/edge/apriltag`, QoS 0).
   검출된 태그 전부를 배열로, 시각은 Unix epoch.

2. build_debug_record() — 사람과 개발용 로컬 로그(JSONL).
   같은 관측에 부가 측정값(range·elevation·corners 등)까지 담는다. 이 형식은 어디로도
   전송되지 않으므로 필드를 늘려도 계약에 영향이 없다.

detector를 런타임에 끌어오지 않는다 — TagObservation은 타입 힌트로만 쓰므로, 이 모듈은
pupil_apriltags 없이도 import 되어 페이로드만 따로 검증할 수 있다.
"""

from __future__ import annotations

from pathlib import Path
from typing import TYPE_CHECKING

from apriltag_nav import config

if TYPE_CHECKING:
    from datetime import datetime

    from apriltag_nav.detector import TagObservation


def _round(value: float | None, digits: int) -> float | None:
    return None if value is None else round(value, digits)


class SeqCounter:
    """디버그 로그의 순번. 재부팅 후에도 이어진다.

    매 프레임 디스크에 쓰면 30Hz로 파일을 두들기게 되므로, 시작할 때 블록 단위로
    미리 선점해 두고 메모리에서만 증가시킨다. 비정상 종료 시 선점분만큼 건너뛰지만,
    받는 쪽은 단조 증가만 보므로 문제가 없다 (연속성은 요구하지 않는다).
    """

    def __init__(self, path: str | None = None, block: int | None = None):
        self._path = Path(path or config.SEQ_STATE_PATH)
        block = block or config.SEQ_RESERVE_BLOCK
        start = 0
        try:
            start = int(self._path.read_text().strip())
        except (OSError, ValueError):
            pass  # 파일이 없거나 깨졌으면 0부터 — 최초 실행이거나 초기화된 상태
        self._next = start
        try:
            self._path.write_text(str(start + block))
        except OSError:
            pass  # 쓰기 실패해도 이번 실행은 계속한다 (메모리 카운터는 유효)

    def next(self) -> int:
        value = self._next
        self._next += 1
        return value


def select_target(observations: list[TagObservation]) -> TagObservation | None:
    """가장 가까운 태그를 고른다 — **로컬 디버그 로그와 시각화 전용**이다.

    계약(build_tag_report)은 검출된 태그를 전부 보내고 고르지 않는다. 어느 태그를
    따라갈지는 임무 맥락을 아는 Pi가 정한다. 이 함수는 "지금 뭘 보고 있나"를 사람이
    한 줄로 읽으려고 남겨둔 것이므로, 여기 규칙을 바꿔도 Pi로 가는 값은 안 바뀐다.

    pose를 못 구한 태그는 거리를 모르므로 후보에서 제외한다.
    """
    with_pose = [o for o in observations if o.pose_valid]
    if not with_pose:
        return None
    return min(with_pose, key=lambda o: o.z_m)


def _wire_tag(obs: TagObservation) -> dict:
    """태그 하나를 계약 형식으로 (§2).

    **bearing과 yaw는 다른 값이고, 바꿔 넣으면 조용히 틀린다.**
      bearing — 태그가 화면 중심 기준 어느 쪽에 있는가 = atan2(x, z). Pi가 조향에 쓴다.
      yaw     — 태그 평면이 얼마나 비스듬한가(수직축 회전). Pi가 정면 정렬에 쓴다.
    태그를 정면으로 보면서 옆에 두면 yaw≈0, bearing≠0 이다.

    pose를 못 구한 태그는 tz·bearing·yaw 키를 **아예 넣지 않는다**. null로 넣으면 받는
    쪽이 float(None)으로 깨지거나 0으로 읽어 "거리 0 = 도착"으로 오해한다. 키가 없으면
    Pi는 거리 미상인 태그로 흘려보낸다.
    """
    tag = {
        "id": obs.tag_id,
        "cx": round(obs.center[0], 2),
        "cy": round(obs.center[1], 2),
    }
    if obs.pose_valid:
        tag["tx"] = round(obs.x_m, 4)
        tag["ty"] = round(obs.y_m, 4)
        tag["tz"] = round(obs.z_m, 4)
        tag["bearing"] = round(obs.bearing_deg, 3)
        if obs.rotation_deg:
            tag["yaw"] = round(obs.rotation_deg[1], 3)
    # Pi의 APRILTAG_MIN_MARGIN 필터가 이 값을 본다. 안 보내면 그 필터가 통째로 꺼지고,
    # 벽·문틀 무늬에서 생긴 오검출(실측 margin 0.24)이 엉뚱한 id로 주행에 들어간다.
    tag["decision_margin"] = round(obs.decision_margin, 2)
    return tag


def build_tag_report(observations: list[TagObservation], seq: int,
                     captured_at: datetime) -> dict:
    """Pi로 보낼 관측 보고 (젯슨→파이 AprilTag 계약 §2).

    검출된 태그를 **전부** 담는다. 고르지 않는다 — 임무 맥락은 Pi가 안다.

    **태그가 없어도 매 프레임 발행한다**(tags: []). 침묵으로 "태그 없음"을 표현하면
    안 된다 — Pi는 0.3초 이상 미수신을 젯슨·링크 이상으로 보고 차를 세운다(§3).
    빈 배열은 "탐색 계속", 침묵은 "정지"다.
    """
    return {
        # 프레임 번호. Pi가 유실량을 센다. 프로세스 수명 동안 1씩 증가하고 재시작하면
        # 0부터 다시 — 재시작은 어차피 0.3초 침묵으로 먼저 드러난다.
        "seq": seq,
        # 젯슨 촬영 시각(epoch 초). Pi의 신선도 판정에는 쓰이지 않는다 — 두 기기 시계가
        # 동기화돼 있지 않아(젯슨 컨테이너는 UTC) Pi는 자기 도착 시각으로 판단한다.
        # 이 값은 젯슨 내부 지연을 보는 참고값이다.
        "ts": round(captured_at.timestamp(), 3),
        "tags": [_wire_tag(o) for o in observations],
    }


def build_status(uptime_s: float, fps: float, captured_at: datetime) -> dict:
    """헬스체크 (`robot/edge/status`, 5초 주기). 계약이 요구하는 채널은 아니지만,
    빈 배열 연속 발행과 조합하면 "카메라는 살아있고 태그만 없음"과 "젯슨 프로세스 죽음"을
    Pi가 fps까지 보고 구분할 수 있다."""
    return {
        "uptime_s": round(uptime_s, 1),
        "fps": round(fps, 1),
        "queue_depth": 0,  # 프레임을 큐에 쌓지 않고 즉시 처리한다
        "timestamp": captured_at.timestamp(),
    }


def _tag_payload(obs: TagObservation) -> dict:
    payload = {
        "tag_id": obs.tag_id,
        "pose_valid": obs.pose_valid,
        # pose 실패 시 null. 0으로 채우면 "거리 0 = 도착"으로 오해된다 (명세서 §4.3).
        "distance_m": _round(obs.z_m, 4),
        "lateral_offset_m": _round(obs.x_m, 4),
        "vertical_offset_m": _round(obs.y_m, 4),
        "range_m": _round(obs.range_m, 4),
        "bearing_deg": _round(obs.bearing_deg, 3),
        "elevation_deg": _round(obs.elevation_deg, 3),
        # 태그 자체의 기울기. 카메라 축 기준 회전(도).
        "rotation_deg": None if obs.rotation_deg is None else {
            "x": round(obs.rotation_deg[0], 3),
            "y": round(obs.rotation_deg[1], 3),
            "z": round(obs.rotation_deg[2], 3),
        },
        # 아래 값들은 pose 실패와 무관하게 항상 유효하다 — 거리는 몰라도 방향은 안다.
        "center_px": {"x": round(obs.center[0], 2), "y": round(obs.center[1], 2)},
        "corners_px": [[round(float(px), 2), round(float(py), 2)] for px, py in obs.corners],
        "horizontal_offset_ratio": round(obs.horizontal_offset_ratio, 4),
        "decision_margin": round(obs.decision_margin, 2),
    }
    return payload


def build_debug_record(
    observations: list[TagObservation],
    seq: int,
    captured_at: datetime,
    frame_size: tuple[int, int],
    target_tag_id: int | None = None,
) -> dict:
    """로컬 디버그 로그 한 줄. **Pi로 가는 형식이 아니다** (그쪽은 build_tag_report).

    검출된 태그를 전부 담고, 그중 가장 가까운 것을 target_tag_id로 표시한다. 계약은
    태그를 고르지 않지만(Pi가 고른다), 로그만으로 "그때 뭐가 보였나"를 되짚으려면
    사람이 기준 삼을 태그 하나가 있는 편이 낫다.

    frame_size는 config가 아니라 **실제 프레임 크기**를 넣는다. 카메라가 요청 해상도를
    무시하고 다른 크기를 줄 수 있는데, 그 사실이 로그에 드러나야 좌표를 잘못
    해석하지 않는다.
    """
    return {
        "schema_version": config.SCHEMA_VERSION,
        "device_id": config.DEVICE_ID,
        "seq": seq,
        # 촬영 시각. 사람이 읽는 로그이므로 epoch 대신 오프셋 포함 ISO 8601을 쓴다.
        "captured_at": captured_at.astimezone().isoformat(timespec="milliseconds"),
        "target_tag_id": target_tag_id,
        "frame_width_px": frame_size[0],
        "frame_height_px": frame_size[1],
        "calibrated": config.CAMERA_CALIBRATED,
        "tags": [_tag_payload(o) for o in observations],
    }
