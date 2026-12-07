"""Phase 2 — YOLO 탐지 (animal 클래스만, 얇은 시각화).

엔진 경로/imgsz는 config에서 받아 c/e 어느 모델이든 그대로 돌릴 수 있게 모델 비종속으로 둔다.
person/vehicle 클래스는 결과에서 아예 버린다 — 이 디바이스는 동물 "유무"만 본다.

시각화: `supervision` 패키지가 이미지에 없고(설치 시 numpy 충돌 위험) 명세서가 이를
fallback으로 명시하고 있어, 커스텀 cv2.rectangle(thickness=1) + cv2.putText로 직접 그린다.
"""

import logging
from dataclasses import dataclass

import cv2
import numpy as np
from ultralytics import YOLO

from pipeline import config

logger = logging.getLogger(__name__)


@dataclass
class Detection:
    xyxy: tuple  # (x1, y1, x2, y2) 픽셀 좌표
    confidence: float


class AnimalDetector:
    """MDV6 YOLO 엔진으로 animal 클래스만 탐지한다."""

    def __init__(self, engine_path: str = config.DETECTOR_ENGINE_PATH, imgsz: int = config.DETECTOR_IMGSZ):
        self.model = YOLO(engine_path, task="detect")
        self.imgsz = imgsz
        logger.info("탐지 모델 로드: %s (imgsz=%d)", engine_path, imgsz)

    def detect(self, frame: np.ndarray) -> list[Detection]:
        """animal 클래스만 필터링해 Detection 리스트로 반환한다.

        conf/iou는 config의 CONF_THRES/NMS_IOU를 그대로 쓰고, 프레임 면적 대비
        MIN_OBJECT_AREA_RATIO 미만인 작은 박스는 후보에서 제외한다.
        """
        results = self.model.predict(
            frame,
            imgsz=self.imgsz,
            conf=config.CONF_THRES,
            iou=config.NMS_IOU,
            classes=[config.ANIMAL_CLASS_IDX],
            verbose=False,
        )[0]

        boxes = results.boxes
        if boxes is None or len(boxes) == 0:
            return []

        frame_area = frame.shape[0] * frame.shape[1]
        detections = []
        for box in boxes:
            x1, y1, x2, y2 = box.xyxy[0].tolist()
            area_ratio = (x2 - x1) * (y2 - y1) / frame_area
            if area_ratio < config.MIN_OBJECT_AREA_RATIO:
                continue
            detections.append(Detection(xyxy=(x1, y1, x2, y2), confidence=float(box.conf[0])))

        return detections


def draw_detections(frame: np.ndarray, detections: list[Detection]) -> np.ndarray:
    """animal 탐지 결과만 얇은 박스(1px)·작은 반투명 라벨로 그린 사본을 반환한다."""
    annotated = frame.copy()
    for det in detections:
        x1, y1, x2, y2 = (int(round(v)) for v in det.xyxy)
        cv2.rectangle(annotated, (x1, y1), (x2, y2), (0, 255, 0), config.VIZ_BOX_THICKNESS)

        label = config.VIZ_LABEL_FORMAT.format(conf=det.confidence)
        (tw, th), baseline = cv2.getTextSize(
            label, cv2.FONT_HERSHEY_SIMPLEX, config.VIZ_TEXT_SCALE, config.VIZ_TEXT_THICKNESS
        )
        label_top = max(y1 - th - baseline - 2, 0)
        overlay = annotated.copy()
        cv2.rectangle(overlay, (x1, label_top), (x1 + tw + 2, y1), (0, 255, 0), -1)
        cv2.addWeighted(overlay, 0.5, annotated, 0.5, 0, annotated)
        cv2.putText(
            annotated, label, (x1 + 1, y1 - baseline - 1 if y1 - baseline - 1 > 0 else th),
            cv2.FONT_HERSHEY_SIMPLEX, config.VIZ_TEXT_SCALE, (255, 255, 255),
            config.VIZ_TEXT_THICKNESS, cv2.LINE_AA,
        )
    return annotated


if __name__ == "__main__":
    import time

    from pipeline.camera import CameraStream

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    print("탐지 모듈 단독 테스트 시작 (Ctrl+C로 종료)")
    detector = AnimalDetector()
    stream = CameraStream()
    n, t0, total_dets = 0, time.time(), 0
    try:
        for frame in stream.frames():
            dets = detector.detect(frame)
            total_dets += len(dets)
            n += 1
            if n % 30 == 0:
                elapsed = time.time() - t0
                print(
                    f"[{n}프레임] FPS={n / elapsed:.1f} 누적탐지={total_dets} "
                    f"최근프레임탐지={len(dets)}"
                )
    except KeyboardInterrupt:
        print(f"\n종료: 총 {n}프레임, 누적 탐지 {total_dets}건")
    finally:
        stream.release()
