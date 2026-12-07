"""Phase 4 — Crop + 전처리.

track이 살아있는 동안 프레임마다 bbox 기준으로 crop하고, 종횡비 유지 리사이즈 + 패딩으로
TARGET_SIZE 정사각형 "후보" 이미지를 만든다. 대표 이미지를 고르는 건 Phase 5(quality)의
책임이라, 여기서는 seq 번호나 파일명을 확정하지 않는다.
"""

from dataclasses import dataclass
from datetime import datetime

import cv2
import numpy as np

from pipeline import config


@dataclass
class CropCandidate:
    image: np.ndarray   # TARGET_SIZE x TARGET_SIZE, OpenCV 기본 BGR 순서
    confidence: float
    captured_at: datetime
    xyxy: tuple          # crop 이전 원본 프레임 기준 bbox (Phase5 경계접촉 판정에 사용)
    frame_shape: tuple   # (h, w) — 경계접촉 판정에 필요


def crop_with_margin(frame: np.ndarray, xyxy: tuple):
    """bbox에 BBOX_MARGIN 여백을 더해 crop한다.

    프레임 경계를 넘는 여백은 클램프해서 보정한다. 결과가 MIN_CROP보다 작으면
    후보에서 제외하기 위해 None을 반환한다.
    """
    h, w = frame.shape[:2]
    x1, y1, x2, y2 = xyxy
    bw, bh = x2 - x1, y2 - y1
    mx, my = bw * config.BBOX_MARGIN, bh * config.BBOX_MARGIN

    x1 = max(0, int(round(x1 - mx)))
    y1 = max(0, int(round(y1 - my)))
    x2 = min(w, int(round(x2 + mx)))
    y2 = min(h, int(round(y2 + my)))

    if x2 - x1 < config.MIN_CROP or y2 - y1 < config.MIN_CROP:
        return None

    return frame[y1:y2, x1:x2]


def resize_with_padding(crop: np.ndarray, target: int = config.TARGET_SIZE) -> np.ndarray:
    """종횡비를 유지한 채 target x target으로 리사이즈하고, 빈 영역은 검은색으로 패딩한다."""
    h, w = crop.shape[:2]
    scale = target / max(h, w)
    new_w, new_h = max(1, round(w * scale)), max(1, round(h * scale))
    resized = cv2.resize(crop, (new_w, new_h), interpolation=cv2.INTER_AREA)

    canvas = np.zeros((target, target, 3), dtype=np.uint8)
    top = (target - new_h) // 2
    left = (target - new_w) // 2
    canvas[top:top + new_h, left:left + new_w] = resized
    return canvas


def make_candidate(frame: np.ndarray, xyxy: tuple, confidence: float, captured_at: datetime) -> CropCandidate | None:
    """crop_with_margin -> resize_with_padding까지 한 번에 처리. MIN_CROP 미달이면 None."""
    crop = crop_with_margin(frame, xyxy)
    if crop is None:
        return None
    resized = resize_with_padding(crop)
    return CropCandidate(
        image=resized, confidence=confidence, captured_at=captured_at,
        xyxy=xyxy, frame_shape=frame.shape[:2],
    )


def encode_jpeg(image: np.ndarray) -> bytes:
    """JPEG_QUALITY로 인코딩한다.

    cv2.imencode는 BGR 순서를 기대한다 — 여기서 RGB로 바꿔서 넘기면 오히려 색이
    반전된 JPEG가 나온다. BGR 그대로 인코딩해야 PIL 등 표준 디코더로 열었을 때
    정상적인 RGB 색상으로 해석되므로, "RGB JPEG" 요구사항은 이 방식으로 충족된다.
    """
    ok, buf = cv2.imencode(".jpg", image, [cv2.IMWRITE_JPEG_QUALITY, config.JPEG_QUALITY])
    if not ok:
        raise RuntimeError("JPEG 인코딩 실패")
    return buf.tobytes()


if __name__ == "__main__":
    from datetime import timezone

    print("crop 모듈 단독 테스트")
    frame = cv2.imread("samples/images/val/1 (54).jpg")
    print("원본 shape:", frame.shape)

    # 정상 케이스
    cand = make_candidate(frame, (20, 10, 200, 150), confidence=0.9, captured_at=datetime.now(timezone.utc))
    assert cand is not None
    assert cand.image.shape == (config.TARGET_SIZE, config.TARGET_SIZE, 3)
    print(f"정상 crop: 결과 shape={cand.image.shape}")
    cv2.imwrite("pipeline/_crop_test.jpg", cand.image)
    jpeg_bytes = encode_jpeg(cand.image)
    print(f"JPEG 인코딩: {len(jpeg_bytes)} bytes -> pipeline/_crop_test.jpg 로 저장")

    # MIN_CROP 미달 케이스 (아주 작은 bbox)
    tiny = make_candidate(frame, (0, 0, 5, 5), confidence=0.5, captured_at=datetime.now(timezone.utc))
    assert tiny is None
    print("MIN_CROP 미달 시 None 반환: OK")

    print("모든 검증 통과")
