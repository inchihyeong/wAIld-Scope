"""Phase 6 출력 — 트랙 관측 데이터를 라즈베리파이로 발행한다.

젯슨-라즈베리 내부 통신 명세서 §5. MQTT `robot/edge/observation`, QoS 1.

순서가 계약이다 (§4.2, §7): **crop 업로드가 모두 끝난 뒤에만** 관측을 발행한다.
업로드 실패한 이미지는 images 목록에서 빼고, 전부 실패하면 관측 자체를 발행하지 않고
로컬에 보존한다 — 관측은 이미지 1장 이상이 필수다(엣지 명세 §3.3).

Jetson이 보내지 않는 것 (§5.2):
  - gps, environment  : Pi가 자기 센서에서 주입한다
  - event_id, s3_key  : Pi가 생성한다 (device_id:track_id:first_seen_at의 UUIDv5)
  - device_id         : 페이로드에 없다
  - 종 힌트 3필드      : 현 펌웨어는 이진 탐지기다

이전 구현은 Jetson이 event_id를 만들어 Core API로 직접 POST했다. 그 구조는 폐기됐다.
"""

import json
import logging
import os
from datetime import datetime, timedelta, timezone

from pipeline import config
from pipeline.quality import RepresentativeImage
from pipeline.tracker import Track
from pipeline.uploader import CropUploader, CropUploadError, PiCropUploader

logger = logging.getLogger(__name__)

KST = timezone(timedelta(hours=9))


def _iso(dt: datetime) -> str:
    """ISO 8601 + 오프셋. 관측 데이터의 모든 시각에 오프셋이 필수다(§2).

    Pi는 이 값을 변환 없이 그대로 Core API 이벤트에 넣으므로, 여기서 오프셋을 빠뜨리면
    Core가 422로 거부한다.
    """
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=KST)
    return dt.astimezone(KST).isoformat(timespec="milliseconds")


def _ts_to_kst(unix_ts: float) -> datetime:
    return datetime.fromtimestamp(unix_ts, tz=KST)


def normalized_bbox(rep: RepresentativeImage) -> dict | None:
    """원본 프레임 기준 [0,1] 정규화 bbox (§5.2).

    `x_max > x_min`, `y_max > y_min` 검증은 **Jetson 책임**이다 — 위반하면 Core가 422로
    거부하므로 발행 전에 걸러야 한다. 어긋나면 None을 돌려주고 호출자가 그 이미지를 뺀다.
    """
    frame_h, frame_w = rep.frame_shape[0], rep.frame_shape[1]
    if frame_w <= 0 or frame_h <= 0:
        return None

    x_min, y_min = rep.xyxy[0] / frame_w, rep.xyxy[1] / frame_h
    x_max, y_max = rep.xyxy[2] / frame_w, rep.xyxy[3] / frame_h
    # 경계에 걸친 박스가 [0,1]을 살짝 넘어오는 경우가 있어 먼저 자른다
    x_min, y_min = max(0.0, min(1.0, x_min)), max(0.0, min(1.0, y_min))
    x_max, y_max = max(0.0, min(1.0, x_max)), max(0.0, min(1.0, y_max))
    if not (x_max > x_min and y_max > y_min):
        return None

    return {
        "x_min": round(x_min, 4), "y_min": round(y_min, 4),
        "x_max": round(x_max, 4), "y_max": round(y_max, 4),
    }


def build_observation_payload(track: Track, uploaded: list[tuple]) -> dict:
    """명세 §5.2 스키마. uploaded는 (대표이미지, Pi가 준 local_path, image_index) 목록이다."""
    images = []
    for rep, local_path, image_index in uploaded:
        bbox = normalized_bbox(rep)
        if bbox is None:
            logger.error("track %d idx %d: bbox가 유효하지 않아 제외 (xyxy=%s frame=%s)",
                         track.track_id, image_index, rep.xyxy, rep.frame_shape)
            continue
        images.append({
            "local_path": local_path,
            "image_index": image_index,
            "captured_at": _iso(rep.captured_at),
            "detection_confidence": round(rep.detection_confidence, 4),
            "quality_score": round(rep.quality_score, 4),
            "bbox": bbox,
            "frame_width_px": rep.frame_shape[1],
            "frame_height_px": rep.frame_shape[0],
        })

    return {
        "track_id": track.track_id,
        "first_seen_at": _iso(_ts_to_kst(track.first_seen_at)),
        "last_seen_at": _iso(_ts_to_kst(track.last_seen_at)),
        "duration_ms": round(track.duration_s * 1000),
        "frame_count": track.frame_count,
        "valid_frame_count": track.valid_frame_count,
        "images": images,
    }


class ObservationPublisher:
    """MQTT 발행기. QoS 1이라 브로커에 닿으면 최소 1회 전달이 보장된다.

    retain은 쓰지 않는다 — 재접속한 소비자가 과거 관측을 다시 받으면 중복 이벤트가 된다(§2).
    """

    def __init__(self, host: str = config.MQTT_HOST, port: int = config.MQTT_PORT):
        import paho.mqtt.client as mqtt

        self._client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2)
        self._client.on_connect = lambda *a, **k: logger.info("MQTT 연결됨 %s:%d", host, port)
        self._client.on_disconnect = lambda *a, **k: logger.warning("MQTT 연결 끊김 — 재연결 시도")
        try:
            self._client.connect_async(host, port, config.MQTT_KEEPALIVE_S)
            self._client.loop_start()
            logger.info("MQTT %s:%d 연결 시도 중", host, port)
        except OSError as exc:
            logger.warning("MQTT 연결 실패 (%s) — 발행 시 실패로 처리한다", exc)

    def publish(self, payload: dict) -> bool:
        info = self._client.publish(
            config.MQTT_TOPIC_OBSERVATION,
            json.dumps(payload, ensure_ascii=False),
            qos=config.MQTT_QOS_OBSERVATION,
            retain=False,
        )
        # QoS 1은 브로커 ACK까지 받아야 전달됐다고 말할 수 있다. 끊긴 상태면 즉시 실패로
        # 잡아 로컬에 보존한다 — 프로세스가 죽으면 paho의 대기 큐도 함께 사라지기 때문.
        info.wait_for_publish(timeout=config.UPLOAD_TIMEOUT_S)
        return info.is_published()

    def close(self):
        self._client.loop_stop()
        self._client.disconnect()


class ObservationSender:
    """crop 업로드 -> 관측 발행까지 순서대로 처리한다."""

    def __init__(
        self,
        uploader: CropUploader,
        publisher: ObservationPublisher | None = None,
        spool_dir: str = config.SPOOL_DIR,
    ):
        self.uploader = uploader
        self.publisher = publisher
        self.spool_dir = spool_dir
        os.makedirs(self.spool_dir, exist_ok=True)

    def send(self, track: Track, representative_images: list[RepresentativeImage]) -> dict | None:
        """업로드 후 관측을 발행한다. 발행한 payload를 반환하고, 발행하지 않았으면 None.

        processing_status·gps·environment는 받지 않는다 — Pi가 채우는 값이고 이 계약에
        그 필드가 없다.
        """
        if isinstance(self.uploader, PiCropUploader):
            self.uploader.begin_track(track.track_id)
        try:
            uploaded = self._upload_all(track, representative_images)
        finally:
            if isinstance(self.uploader, PiCropUploader):
                self.uploader.end_track(track.track_id)

        payload = build_observation_payload(track, uploaded)

        if not payload["images"]:
            # 이미지 1장 이상이 필수다(§4.2). 빈 목록으로 발행하면 Core가 거부한다.
            logger.error("track %d: 업로드 가능한 이미지가 없어 관측을 발행하지 않는다 (로컬 보존)",
                         track.track_id)
            self._spool_save(payload, reason="no_image")
            return None

        if self.publisher is None:
            logger.warning("track %d: publisher가 없어 발행을 건너뛴다 (로컬 보존)", track.track_id)
            self._spool_save(payload, reason="no_publisher")
            return None

        if self.publisher.publish(payload):
            logger.info("관측 발행 성공: track=%d 이미지=%d장", track.track_id, len(payload["images"]))
            return payload

        logger.error("관측 발행 실패(브로커 미연결) -> 로컬 보존: track=%d", track.track_id)
        self._spool_save(payload, reason="publish_failed")
        return None

    def _upload_all(self, track: Track, reps: list[RepresentativeImage]) -> list[tuple]:
        """image_index는 1부터 트랙 내 순번이다(§4.1). 실패한 이미지는 목록에서 빠지지만
        **남은 이미지의 index를 다시 매기지 않는다** — Pi가 저장한 파일명과 어긋나기 때문."""
        uploaded = []
        for image_index, rep in enumerate(reps[: config.MAX_IMAGES_PER_TRACK], start=1):
            try:
                local_path = self.uploader.upload(rep.jpeg_bytes, track.track_id, image_index)
            except CropUploadError as exc:
                logger.error("track %d idx %d 업로드 포기: %s", track.track_id, image_index, exc)
                continue
            uploaded.append((rep, local_path, image_index))
        return uploaded

    def _spool_save(self, payload: dict, reason: str):
        """발행하지 못한 관측을 보존한다. 자동 재발행은 하지 않는다 — 같은 트랙을 **다른
        내용으로** 다시 발행하면 안 되고(§5.1 first-write-wins), 업로드가 실패한 상태라
        내용이 달라질 수밖에 없다. 수동 확인용 기록이다."""
        path = os.path.join(self.spool_dir, f"track{payload['track_id']}_{reason}.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
        logger.warning("관측 로컬 보존 (%s): %s", reason, path)


if __name__ == "__main__":
    import shutil
    import time

    from pipeline.uploader import LocalMockUploader

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    print("sender 모듈 단독 테스트 (브로커 없이 로컬 보존 경로 검증)")

    track = Track(track_id=86260, first_seen_at=time.time() - 1.8, last_seen_at=time.time(),
                  frame_count=112, valid_frame_count=101, max_confidence=0.95, confidence_sum=80.0)
    rep = RepresentativeImage(
        file_name="x.jpg", jpeg_bytes=b"fake", captured_at=datetime.now(KST),
        detection_confidence=0.803, quality_score=0.778,
        xyxy=(595.2, 453.6, 1113.6, 831.6), frame_shape=(1080, 1920),
    )

    sender = ObservationSender(
        uploader=LocalMockUploader(root_dir="pipeline/_mock_crops_test"),
        publisher=None,
        spool_dir="pipeline/_spool_test",
    )
    assert sender.send(track, [rep]) is None, "publisher가 없으면 발행하지 않아야 한다"

    with open("pipeline/_spool_test/track86260_no_publisher.json", encoding="utf-8") as f:
        saved = json.load(f)
    print("payload:", json.dumps(saved, ensure_ascii=False)[:300])
    assert saved["first_seen_at"].endswith("+09:00"), "오프셋 필수"
    assert set(saved) == {"track_id", "first_seen_at", "last_seen_at", "duration_ms",
                          "frame_count", "valid_frame_count", "images"}, "계약에 없는 필드가 있다"
    img = saved["images"][0]
    assert img["local_path"].endswith("86260_01.jpg"), img["local_path"]
    assert img["image_index"] == 1
    assert img["bbox"]["x_max"] > img["bbox"]["x_min"]
    assert img["bbox"]["y_max"] > img["bbox"]["y_min"]
    print("필드 구성·오프셋·bbox 검증 통과")

    bad = RepresentativeImage(file_name="b.jpg", jpeg_bytes=b"f", captured_at=datetime.now(KST),
                              detection_confidence=0.5, quality_score=0.5,
                              xyxy=(100, 100, 100, 200), frame_shape=(1080, 1920))
    assert normalized_bbox(bad) is None, "x_max == x_min은 걸러야 한다"
    print("bbox 위반 검출 통과")

    shutil.rmtree("pipeline/_mock_crops_test", ignore_errors=True)
    shutil.rmtree("pipeline/_spool_test", ignore_errors=True)
    print("모든 검증 통과")
