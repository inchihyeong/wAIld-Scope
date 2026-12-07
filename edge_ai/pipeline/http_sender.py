"""Phase 6 출력(HTTP 변형) — 트랙 대표 이미지를 detection-event 로 전송한다.

전송 경로: 젯슨 → Pi(로컬 릴레이) → collector(POST /v1/detection-events, §1).
wire format 은 collector 계약과 동일한 multipart/form-data 이고, Pi 는 젯슨이 보낸 요청을
그대로 릴레이한다. 신뢰성(파이 재부팅·링크 단절)은 jetson_sender 의 디스크 스풀이 담당한다.

젯슨이 보내는 필드: image / event_id / device_id / captured_at / detection_confidence
+ 트랙 시간 3필드(first_seen_at / last_seen_at / duration_ms).
temperature_c·humidity_percent·latitude·longitude 는 **Pi 가 자기 센서에서 주입**하므로
여기서 넣지 않는다.

트랙 시간 3필드는 pipeline.sender 의 MQTT 관측 payload 와 같은 표현을 쓴다(§5.2):
시각은 오프셋 포함 ISO 8601(밀리초), 지속시간은 정수 밀리초. **2026-08-06 현재 이 값은
Pi 의 수신 서버(detection_ingest.py)까지는 에러 없이 도달하지만 거기서 버려진다** —
Pi 가 collector.enqueue() 에 고정 인자 목록만 넘기기 때문이다. 그래도 보내는 이유는,
젯슨이 계약상 옳은 값을 내보내는 쪽이 맞고 Pi/백엔드가 필드를 받기 시작하면 젯슨은
고칠 것이 없어야 하기 때문이다.

이 클래스는 pipeline.sender.ObservationSender 와 같은 `send(track, reps)` 인터페이스를
가져 pipeline.main.process_ended_track 에 그대로 끼워넣을 수 있다. crop 업로드(/crops)와
MQTT 관측 발행을 쓰지 않는 대신, 대표 이미지 1장을 곧바로 detection-event 로 만든다.
"""

from __future__ import annotations

import logging
import time
from datetime import datetime, timedelta, timezone
from typing import TYPE_CHECKING

import jetson_sender as sender
from pipeline import config

if TYPE_CHECKING:
    # 타입 힌트 전용. 런타임에 tracker(→ultralytics)·quality(→cv2)를 끌어오지 않게 한다.
    from pipeline.quality import RepresentativeImage
    from pipeline.tracker import Track

logger = logging.getLogger(__name__)

KST = timezone(timedelta(hours=9))


def _iso_kst(unix_ts: float) -> str:
    """Track 의 unix 초를 오프셋 포함 ISO 8601(밀리초)로 바꾼다.

    pipeline.sender._iso 와 같은 형식이지만 그 모듈에서 가져오지 않는다 — pipeline.sender 는
    quality(→cv2)·tracker(→ultralytics)를 모듈 최상단에서 import 하므로, 여기서 끌어오면
    위의 TYPE_CHECKING 가드가 무의미해진다.
    """
    return datetime.fromtimestamp(unix_ts, tz=KST).isoformat(timespec="milliseconds")


class HttpDetectionSender:
    """대표 이미지를 detection-event 로 스풀에 적재한다(전송은 백그라운드 스레드가 수행)."""

    def __init__(self, device_id: str = config.DEVICE_ID, start_background: bool = True):
        self.device_id = device_id
        if start_background:
            # 추론과 같은 프로세스에서 전송 루프를 데몬 스레드로 돌린다. 별도 프로세스로
            # 돌리려면 이 인자를 False 로 두고 `python jetson_sender.py --daemon` 을 띄운다.
            sender.start_background()

    def send(self, track: Track, representative_images: list[RepresentativeImage]) -> int:
        """대표 이미지(최대 MAX_IMAGES_PER_TRACK장)를 각각 하나의 detection-event 로 적재한다.

        반환값은 적재한 건수. process_ended_track 은 truthy 여부만 보므로 0 이면 '전송 없음'.
        """
        sent = 0
        # 트랙 단위 값이라 같은 트랙에서 나온 이미지는 전부 같은 값을 달고 나간다.
        first_seen_at = _iso_kst(track.first_seen_at)
        last_seen_at = _iso_kst(track.last_seen_at)
        duration_ms = round(track.duration_s * 1000)

        for image_index, rep in enumerate(
            representative_images[: config.MAX_IMAGES_PER_TRACK], start=1
        ):
            # 밀리초 정밀도. 같은 트랙의 대표 이미지들은 최소 MIN_TIME_GAP_S(0.5초) 떨어져
            # 있어 밀리초까지 넣으면 event_id 가 이미지마다 유일해진다. 초 단위로 자르면
            # 같은 초에 몰린 이미지의 event_id 가 충돌해 뒤 이미지가 버려진다.
            captured_at = rep.captured_at.isoformat(timespec="milliseconds")
            event_id = sender.submit(
                rep.jpeg_bytes,
                confidence=rep.detection_confidence,
                device_id=self.device_id,
                captured_at=captured_at,
                first_seen_at=first_seen_at,
                last_seen_at=last_seen_at,
                duration_ms=duration_ms,
            )
            logger.info(
                "detection-event 적재 track=%d idx=%d event=%s (conf=%.3f)",
                track.track_id, image_index, event_id, rep.detection_confidence,
            )
            sent += 1

        logger.info(
            "track %d: detection-event %d건 적재 (스풀 %d건 전송 대기)",
            track.track_id, sent, sender.spool_depth(),
        )
        return sent

    def drain(self, timeout: float = 10.0) -> None:
        """종료 직전, 백그라운드 스레드가 스풀을 비울 시간을 잠깐 준다.

        다 못 비워도 손실은 없다 — 스풀은 디스크에 남고, 다음 실행이나 sender_daemon 이
        이어서 전송한다.
        """
        deadline = time.monotonic() + timeout
        while sender.spool_depth() > 0 and time.monotonic() < deadline:
            time.sleep(0.5)
        remaining = sender.spool_depth()
        if remaining:
            logger.warning(
                "종료 시 스풀 %d건 남음 — 백그라운드/데몬이 이어서 전송한다", remaining
            )
