"""Phase 3 — ByteTrack 추적 (상태머신, 유효 track 필터).

ultralytics 내장 ByteTrack을 그대로 쓴다(TRACK_CONF=0.40, 확정값). track_id는
세션 한정 임시 ID다 — 화면 밖으로 나갔다 재등장하면 새 ID가 정상이며, 장기
재식별(Re-ID)은 여기서 시도하지 않는다 (Core AI 영역).

"화면 밖 이동"과 "미탐지"는 ByteTrack 기준으로 같은 신호다: 객체가 프레임을
벗어나면 그 프레임부터 더 이상 탐지되지 않으므로, 결국 MAX_LOST_FRAMES 타임아웃과
동일한 경로로 track이 종료된다. 그래서 별도의 "화면 밖" 판정 로직을 추가하지 않았다.
"""

import logging
import os
import tempfile
import time
from dataclasses import dataclass, field
from enum import Enum

from ultralytics import YOLO

from pipeline import config
from pipeline.detector import Detection

logger = logging.getLogger(__name__)

_tracker_cfg_path: str | None = None


def tracker_config_path() -> str:
    """ByteTrack 설정 파일을 config.py 값에서 만들어 그 경로를 돌려준다.

    **왜 yaml을 손으로 두지 않고 생성하나.** ultralytics 기본 `bytetrack.yaml`은
    `track_buffer: 30`으로 고정이다. 이 값이 `MAX_LOST_FRAMES`보다 짧으면 **ByteTrack이
    우리보다 먼저 track_id를 버린다** — 물체가 다시 잡힐 때 새 id가 발급되고, 우리
    TrackManager는 그걸 다른 개체로 보아 새 Track을 만든다. 그러면 세션 유지
    (`MAX_LOST_FRAMES`)를 아무리 늘려도 소용이 없고, 가만히 있는 물체 하나가 관측 여러
    건으로 쪼개진다.

    2026-08-06 실측이 정확히 그랬다: 기본값 30프레임은 실측 11.1fps에서 2.7초인데
    `MAX_LOST_FRAMES`는 5초라, 인형 하나가 6분 동안 track 5개(47/51/57/59/63)를 만들고
    detection-event 4건을 보냈다.

    두 타임아웃은 반드시 같이 움직여야 해서 파일을 여기서 만든다. yaml을 저장소에 두면
    한쪽만 고쳐놓고 다른 쪽을 잊는 일이 반드시 생긴다.

    나머지 항목은 ultralytics 기본값 그대로다(`NEW_TRACK_THRESH`만 config에서 온다).
    """
    global _tracker_cfg_path
    if _tracker_cfg_path and os.path.exists(_tracker_cfg_path):
        return _tracker_cfg_path

    body = (
        "# pipeline/tracker.py가 pipeline/config.py에서 생성한다. 직접 고치지 말 것.\n"
        "tracker_type: bytetrack\n"
        "track_high_thresh: 0.25\n"
        "track_low_thresh: 0.1\n"
        f"new_track_thresh: {config.NEW_TRACK_THRESH}\n"
        # track_buffer는 MAX_LOST_FRAMES와 같아야 한다. 더 짧으면 ByteTrack이 먼저 id를
        # 버려 관측이 쪼개지고, 더 길면 이미 우리가 끝낸 track의 id가 나중에 되살아난다.
        f"track_buffer: {config.MAX_LOST_FRAMES}\n"
        "match_thresh: 0.8\n"
        "fuse_score: True\n"
    )

    fd, path = tempfile.mkstemp(prefix="bytetrack-wildscope-", suffix=".yaml")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(body)

    _tracker_cfg_path = path
    logger.info("ByteTrack 설정 생성: track_buffer=%d (=MAX_LOST_FRAMES), new_track_thresh=%.2f -> %s",
                config.MAX_LOST_FRAMES, config.NEW_TRACK_THRESH, path)
    return path


class TrackState(Enum):
    CREATED = "CREATED"
    TRACKING = "TRACKING"
    TEMP_LOST = "TEMP_LOST"
    ENDED = "ENDED"


@dataclass
class TrackObservation:
    """한 프레임에서의 관측치. Phase 4(crop)가 그대로 소비할 원자료."""

    frame_idx: int
    timestamp: float
    xyxy: tuple
    confidence: float


@dataclass
class Track:
    track_id: int
    state: TrackState = TrackState.CREATED
    first_seen_at: float = 0.0
    last_seen_at: float = 0.0
    frame_count: int = 0
    valid_frame_count: int = 0
    lost_frames: int = 0
    max_confidence: float = 0.0
    confidence_sum: float = 0.0
    observations: list = field(default_factory=list)

    @property
    def average_confidence(self) -> float:
        if self.valid_frame_count == 0:
            return 0.0
        return self.confidence_sum / self.valid_frame_count

    @property
    def duration_s(self) -> float:
        return self.last_seen_at - self.first_seen_at

    def is_valid(self) -> bool:
        """오탐 필터. 세 조건을 모두 만족해야 분석·전송 대상이 된다.

        1) 최소 유효 프레임 수 · 2) 최소 지속시간 — 단발성 오탐을 걸러낸다.
        3) track 평균 신뢰도(MIN_TRACK_AVG_CONF) — 오래 지속되지만 확신이 낮은 오탐을
           걸러낸다. 1·2로는 막히지 않는다(실측된 오탐이 오히려 더 길었다). 근거와
           재현율 대가는 config.MIN_TRACK_AVG_CONF 주석 참조.
        """
        return self.reject_reason() is None

    def reject_reason(self) -> str | None:
        """왜 버렸는지 사람이 읽을 수 있는 이유. 통과하면 None.

        로그에 이유를 남기려고 분리했다 — "미달"만 찍히면 임계값 중 무엇을 조정해야
        하는지 알 수 없다.
        """
        if self.valid_frame_count < config.MIN_VALID_FRAMES:
            return ("유효 프레임 부족 %d < %d"
                    % (self.valid_frame_count, config.MIN_VALID_FRAMES))
        if self.duration_s < config.MIN_TRACK_DURATION_S:
            return ("지속시간 부족 %.2fs < %.2fs"
                    % (self.duration_s, config.MIN_TRACK_DURATION_S))
        if self.average_confidence < config.MIN_TRACK_AVG_CONF:
            return ("평균 신뢰도 부족 %.3f < %.2f"
                    % (self.average_confidence, config.MIN_TRACK_AVG_CONF))
        return None

    def update(self, detection: Detection, frame_idx: int, timestamp: float):
        self.last_seen_at = timestamp
        self.lost_frames = 0
        self.frame_count += 1
        self.valid_frame_count += 1
        self.max_confidence = max(self.max_confidence, detection.confidence)
        self.confidence_sum += detection.confidence
        self.observations.append(
            TrackObservation(frame_idx=frame_idx, timestamp=timestamp,
                              xyxy=detection.xyxy, confidence=detection.confidence)
        )
        self.state = TrackState.TRACKING


def track_frame(model: YOLO, frame, imgsz: int = config.DETECTOR_IMGSZ) -> list[tuple[int, Detection]]:
    """model.track()으로 이번 프레임의 (track_id, Detection) 목록을 얻는다.

    animal 클래스만, MIN_OBJECT_AREA_RATIO 이상인 박스만 남긴다. 같은 model 인스턴스를
    Phase 2(AnimalDetector)와 공유해 GPU 메모리에 엔진을 두 번 올리지 않는다.
    """
    results = model.track(
        frame,
        imgsz=imgsz,
        conf=config.TRACK_CONF,
        iou=config.NMS_IOU,
        classes=[config.ANIMAL_CLASS_IDX],
        tracker=tracker_config_path(),
        persist=True,
        verbose=False,
    )[0]

    boxes = results.boxes
    if boxes is None or boxes.id is None:
        return []

    frame_area = frame.shape[0] * frame.shape[1]
    ids = boxes.id.int().tolist()
    out = []
    for track_id, box in zip(ids, boxes):
        x1, y1, x2, y2 = box.xyxy[0].tolist()
        area_ratio = (x2 - x1) * (y2 - y1) / frame_area
        if area_ratio < config.MIN_OBJECT_AREA_RATIO:
            continue
        out.append((track_id, Detection(xyxy=(x1, y1, x2, y2), confidence=float(box.conf[0]))))
    return out


class TrackManager:
    """프레임별 (track_id, Detection) 목록을 받아 track 상태머신을 굴린다."""

    def __init__(self):
        self.tracks: dict[int, Track] = {}
        self._frame_idx = 0

    def update(self, tracked_detections: list[tuple[int, Detection]], now: float | None = None) -> list[Track]:
        """이번 프레임 관측을 반영하고, 이번 업데이트로 ENDED된 track 목록을 반환한다.

        now를 명시하지 않으면 실시간(wall-clock)을 쓴다. 영상 파일을 배치로 처리할 때는
        처리 속도가 실제 재생 속도와 다를 수 있으므로(예: 느린 모델), 호출부가 프레임 위치
        기반의 영상 자체 시간을 넘겨서 track 길이가 처리 속도에 왜곡되지 않게 할 수 있다.
        """
        now = time.time() if now is None else now
        self._frame_idx += 1
        seen_ids = set()

        for track_id, det in tracked_detections:
            seen_ids.add(track_id)
            track = self.tracks.get(track_id)
            if track is None:
                track = Track(track_id=track_id, first_seen_at=now)
                self.tracks[track_id] = track
                logger.info("새 track 생성: id=%d", track_id)
            track.update(det, self._frame_idx, now)

        ended = []
        for track_id, track in list(self.tracks.items()):
            if track_id in seen_ids:
                continue
            track.lost_frames += 1
            track.state = TrackState.TEMP_LOST
            if track.lost_frames > config.MAX_LOST_FRAMES:
                track.state = TrackState.ENDED
                ended.append(track)
                reason = track.reject_reason()
                logger.info(
                    "track 종료: id=%d valid=%d/%d duration=%.2fs avg_conf=%.3f -> %s",
                    track_id, track.valid_frame_count, track.frame_count, track.duration_s,
                    track.average_confidence,
                    "유효" if reason is None else "오탐 제외(%s)" % reason,
                )
                del self.tracks[track_id]

        return ended

    def end_all(self) -> list[Track]:
        """스트림 종료 시 살아있는 모든 track을 강제 종료하고 반환한다."""
        ended = []
        for track_id, track in list(self.tracks.items()):
            track.state = TrackState.ENDED
            ended.append(track)
        self.tracks.clear()
        return ended


if __name__ == "__main__":
    from pipeline.camera import CameraStream

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    print("추적 모듈 단독 테스트 시작 (Ctrl+C로 종료)")
    model = YOLO(config.DETECTOR_ENGINE_PATH, task="detect")
    manager = TrackManager()
    stream = CameraStream()
    n = 0
    try:
        for frame in stream.frames():
            tracked = track_frame(model, frame)
            ended = manager.update(tracked)
            for t in ended:
                print(f"[track 종료] id={t.track_id} valid={t.is_valid()} "
                      f"avg_conf={t.average_confidence:.2f} duration={t.duration_s:.2f}s")
            n += 1
            if n % 60 == 0:
                print(f"[{n}프레임] 활성 track={len(manager.tracks)}")
    except KeyboardInterrupt:
        ended = manager.end_all()
        print(f"\n종료: 총 {n}프레임. 스트림 종료로 강제 종료된 track {len(ended)}개")
    finally:
        stream.release()
