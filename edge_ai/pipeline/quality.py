"""Phase 5 — 이미지 품질 평가 + 대표 이미지 선별 (명세서 8·9장).

품질 점수 = 탐지신뢰도 + 객체크기점수 + 선명도점수 + 객체완전성점수 − 경계접촉감점 − 가림감점
(명세서 8.5 그대로. 8.1 표에는 "밝기"도 평가 항목으로 나오지만 8.5 공식에는 빠져 있어
— 명세서 자체의 불일치 — 여기서는 8.5 공식을 문자 그대로 따르고 밝기는 반영하지 않았다.
TODO: 실제 데이터 검증 시 밝기 포함 여부를 팀에서 확정.)

가림/완전성 등 정확한 계산식이 명세서에 없는 항목은 실제 데이터로 재보정하기 전까지의
잠정 휴리스틱이다 (전부 config.py 상수로 노출해 조정 가능).
"""

import logging
from dataclasses import dataclass
from datetime import datetime

import cv2
import numpy as np

from pipeline import config
from pipeline.cropper import CropCandidate, encode_jpeg

logger = logging.getLogger(__name__)


# ── 개별 점수 항목 ────────────────────────────────────────

def sharpness_variance(image: np.ndarray) -> float:
    """Laplacian Variance. 클수록 선명하다 (명세서 8.2)."""
    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    return float(cv2.Laplacian(gray, cv2.CV_64F).var())


def size_score(xyxy: tuple, frame_shape: tuple) -> float:
    """object_area_ratio = bounding_box_area / frame_area (명세서 8.3, 그대로 [0,1] 점수로 사용)."""
    h, w = frame_shape
    x1, y1, x2, y2 = xyxy
    return ((x2 - x1) * (y2 - y1)) / (w * h)


def boundary_penalty(xyxy: tuple, frame_shape: tuple) -> float:
    """bbox가 프레임 외곽에 맞닿아 있으면 감점 (명세서 8.4). 접촉 여부는 이진 판정."""
    h, w = frame_shape
    x1, y1, x2, y2 = xyxy
    tol = config.BOUNDARY_TOLERANCE_PX
    touches = x1 <= tol or y1 <= tol or x2 >= w - tol or y2 >= h - tol
    return config.QUALITY_PENALTY_BOUNDARY if touches else 0.0


def completeness_score(xyxy: tuple) -> float:
    """휴리스틱: bbox 가로/세로 비가 COMPLETENESS_ASPECT_RANGE 밖이면 몸의 일부만
    보이는 슬리버(sliver)일 가능성이 높다고 보고 감점한다. (명세서에 정확한 계산식 없음 — 잠정)
    """
    x1, y1, x2, y2 = xyxy
    w, h = x2 - x1, y2 - y1
    if h <= 0 or w <= 0:
        return 0.0
    ratio = w / h
    lo, hi = config.COMPLETENESS_ASPECT_RANGE
    if lo <= ratio <= hi:
        return 1.0
    dist = (lo - ratio) if ratio < lo else (ratio - hi)
    return max(0.0, 1.0 - dist)


def occlusion_penalty(xyxy: tuple, other_boxes: list[tuple] | None) -> float:
    """휴리스틱: 같은 프레임의 다른 동물 bbox와 겹치는 비율이 클수록 "가려짐"으로 보고 감점한다.
    (명세서에 정확한 계산식 없음 — 잠정. other_boxes가 없으면 감점 없음.)
    """
    if not other_boxes:
        return 0.0
    x1, y1, x2, y2 = xyxy
    area = max(0.0, x2 - x1) * max(0.0, y2 - y1)
    if area == 0:
        return 0.0

    max_overlap_ratio = 0.0
    for ox1, oy1, ox2, oy2 in other_boxes:
        ix1, iy1 = max(x1, ox1), max(y1, oy1)
        ix2, iy2 = min(x2, ox2), min(y2, oy2)
        inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
        max_overlap_ratio = max(max_overlap_ratio, inter / area)

    return config.QUALITY_PENALTY_OCCLUSION * max_overlap_ratio


_POSITIVE_WEIGHT_SUM = (
    config.QUALITY_WEIGHT_CONFIDENCE + config.QUALITY_WEIGHT_SIZE
    + config.QUALITY_WEIGHT_SHARPNESS + config.QUALITY_WEIGHT_COMPLETENESS
)


def compute_quality_score(candidate: CropCandidate, other_boxes_in_frame: list[tuple] | None = None) -> tuple[float, dict]:
    """품질 점수와 세부 breakdown을 반환한다 (breakdown은 디버깅/조정용).

    명세서 8.5 공식(신뢰도+크기+선명도+완전성−경계접촉−가림)을 **전체를 가중치 합으로
    나눠** [0,1]로 정규화한다. 엣지 수집 이벤트 명세서 3.3의 `quality_score: float 0~1`
    제약을 맞추기 위함이다.

    감점도 양의 항목과 **같은 스케일로 나눈다.** 예전에는 양의 항목만 4로 나누고 감점은
    원래 크기(경계접촉 1.0)로 뺐는데, 그러면 경계에 한 번 닿는 것만으로 정규화된 점수
    전체(최대 1.0)가 지워져 score가 0이 됐다. 실측에서 프레임 가장자리에 걸친 동물의
    대표 이미지 5장이 전부 0.0으로 나왔고, 그 결과
      - 보고값이 무의미해지고 (백엔드는 quality_score가 가장 높은 1장을 고른다)
      - _greedy_select의 정렬이 무력화돼 품질 순이 아니라 시간 순으로 뽑혔다.
    """
    sharp_raw = sharpness_variance(candidate.image)
    breakdown = {
        "confidence": candidate.confidence * config.QUALITY_WEIGHT_CONFIDENCE,
        "size": size_score(candidate.xyxy, candidate.frame_shape) * config.QUALITY_WEIGHT_SIZE,
        "sharpness": min(1.0, sharp_raw / config.SHARPNESS_SCORE_NORM) * config.QUALITY_WEIGHT_SHARPNESS,
        "completeness": completeness_score(candidate.xyxy) * config.QUALITY_WEIGHT_COMPLETENESS,
        "boundary_penalty": -boundary_penalty(candidate.xyxy, candidate.frame_shape),
        "occlusion_penalty": -occlusion_penalty(candidate.xyxy, other_boxes_in_frame),
        "sharpness_raw": sharp_raw,
    }
    positive_sum = breakdown["confidence"] + breakdown["size"] + breakdown["sharpness"] + breakdown["completeness"]
    penalty_sum = -breakdown["boundary_penalty"] - breakdown["occlusion_penalty"]
    raw = positive_sum - penalty_sum
    score = max(0.0, min(1.0, raw / _POSITIVE_WEIGHT_SUM)) if _POSITIVE_WEIGHT_SUM else 0.0
    return score, breakdown


# ── 유사 이미지 제거 (Perceptual Hash) ────────────────────

def phash(image: np.ndarray, hash_size: int = 8) -> int:
    """간단한 DCT 기반 perceptual hash. 64비트 정수로 반환한다.
    (imagehash 등 추가 pip 의존성 없이 cv2 DCT만으로 구현 — numpy/opencv 버전 충돌 회피.)
    """
    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY).astype(np.float32)
    resized = cv2.resize(gray, (32, 32), interpolation=cv2.INTER_AREA)
    dct = cv2.dct(resized)
    low_freq = dct[:hash_size, :hash_size]
    # DC 성분([0,0])은 절대 밝기라 해싱에서 제외
    coeffs = low_freq.flatten()[1:]
    median = np.median(coeffs)
    bits = (coeffs > median).astype(np.uint64)
    h = 0
    for b in bits:
        h = (h << 1) | int(b)
    return h


def hamming_distance(a: int, b: int) -> int:
    return bin(a ^ b).count("1")


# ── 대표 이미지 선별 ──────────────────────────────────────

@dataclass
class RepresentativeImage:
    file_name: str
    jpeg_bytes: bytes
    captured_at: datetime
    detection_confidence: float
    quality_score: float
    xyxy: tuple          # 원본 프레임 기준 bbox 픽셀 좌표 (crop 여백 추가 전)
    frame_shape: tuple   # (h, w) — bbox를 [0,1] 정규화할 때 필요 (엣지 수집 이벤트 명세서 3.4)


def _build_file_name(track_id: int, captured_at: datetime, seq: int) -> str:
    """DEVICE01_TRACK0007_20260720T143210_01.jpg 형식 (명세서 10.3)."""
    device_id_compact = config.DEVICE_ID.replace("_", "")
    timestamp = captured_at.strftime("%Y%m%dT%H%M%S")
    return config.FILENAME_FORMAT.format(
        device_id=device_id_compact, track_id=track_id, timestamp=timestamp, seq=seq
    )


def _greedy_select(scored: list[tuple[CropCandidate, float, int]], enforce_time_gap: bool) -> list[tuple[CropCandidate, float, int]]:
    """quality_score 내림차순으로, 시간 간격/phash 중복 조건을 만족하는 것만 최대 MAX_REP_IMAGES개 고른다."""
    selected: list[tuple[CropCandidate, float, int]] = []
    for cand, score, h in scored:
        if len(selected) >= config.MAX_REP_IMAGES:
            break
        if enforce_time_gap and any(
            abs((cand.captured_at - s_cand.captured_at).total_seconds()) < config.MIN_TIME_GAP_S
            for s_cand, _, _ in selected
        ):
            continue
        if any(hamming_distance(h, s_h) <= config.PHASH_SIMILARITY_THRES for _, _, s_h in selected):
            continue  # 유사 이미지 중복 — 이미 더 높은 품질의 유사 이미지를 선택했으므로 건너뜀
        selected.append((cand, score, h))
    return selected


def select_representative_images(
    track_id: int,
    candidates: list[CropCandidate],
    other_boxes_by_frame: list[list[tuple]] | None = None,
) -> tuple[list[RepresentativeImage], str]:
    """대표 이미지 1~5장을 선별한다 (명세서 9장).

    반환: (대표 이미지 목록, image_quality_status). image_quality_status는 "OK" 또는
    "LOW_QUALITY"(시간 간격 조건을 완화해서 겨우 채운 경우, 명세서 12.4). 유효 이미지가
    하나도 없으면 빈 리스트를 반환하며, 호출부가 processing_status=REJECTED_NO_VALID_IMAGE로
    매핑해야 한다.
    """
    if other_boxes_by_frame is None:
        other_boxes_by_frame = [None] * len(candidates)

    # 1) 선명도 하한 미달은 후보에서 완전히 제외 (명세서 8.2)
    valid = [
        (c, ob) for c, ob in zip(candidates, other_boxes_by_frame)
        if sharpness_variance(c.image) >= config.SHARPNESS_THRES
    ]
    if not valid:
        logger.warning("track %d: 선명도 기준을 만족하는 이미지가 없음 -> REJECTED_NO_VALID_IMAGE", track_id)
        return [], "REJECTED"

    scored = []
    for cand, other_boxes in valid:
        score, _ = compute_quality_score(cand, other_boxes)
        scored.append((cand, score, phash(cand.image)))
    scored.sort(key=lambda x: x[1], reverse=True)

    selected = _greedy_select(scored, enforce_time_gap=True)
    status = "OK"

    if len(selected) < config.MIN_REP_IMAGES:
        # 명세서 9.5: 동물이 짧게 등장한 경우 시간 간격 조건을 완화해서 최소 한 장 이상 확보
        logger.info("track %d: 시간 간격 조건 완화 (정상 선별 %d장 < 최소 %d장)",
                    track_id, len(selected), config.MIN_REP_IMAGES)
        selected = _greedy_select(scored, enforce_time_gap=False)
        status = "LOW_QUALITY"

    representative_images = []
    for seq, (cand, score, _h) in enumerate(sorted(selected, key=lambda x: x[0].captured_at), start=1):
        representative_images.append(RepresentativeImage(
            file_name=_build_file_name(track_id, cand.captured_at, seq),
            jpeg_bytes=encode_jpeg(cand.image),
            captured_at=cand.captured_at,
            detection_confidence=cand.confidence,
            quality_score=round(score, 4),
            xyxy=cand.xyxy,
            frame_shape=cand.frame_shape,
        ))

    return representative_images, status


if __name__ == "__main__":
    from datetime import timedelta, timezone

    import numpy as np

    print("품질 평가 모듈 단독 테스트")
    frame = cv2.imread("samples/images/val/1 (54).jpg")
    base_t = datetime.now(timezone.utc)

    from pipeline.cropper import make_candidate

    # 서로 다른 시각의 후보 여러 개 생성 (동일 이미지 재사용, captured_at만 다르게)
    candidates = []
    for i in range(6):
        c = make_candidate(frame, (20, 10, 200, 150), confidence=0.7 + i * 0.03,
                            captured_at=base_t + timedelta(seconds=i * 0.3))
        candidates.append(c)

    reps, status = select_representative_images(track_id=7, candidates=candidates)
    print(f"status={status}, 대표 이미지 {len(reps)}장")
    for r in reps:
        print(f"  {r.file_name} quality_score={r.quality_score} conf={r.detection_confidence:.2f} "
              f"jpeg_bytes={len(r.jpeg_bytes)}")

    # 선명도 미달 -> REJECTED_NO_VALID_IMAGE 경로 확인
    blank = np.zeros((300, 300, 3), dtype=np.uint8)  # 완전히 단색 -> Laplacian variance == 0
    from pipeline.cropper import CropCandidate
    blank_cand = CropCandidate(image=blank, confidence=0.9, captured_at=base_t, xyxy=(0, 0, 300, 300), frame_shape=(300, 300))
    reps2, status2 = select_representative_images(track_id=8, candidates=[blank_cand])
    assert status2 == "REJECTED" and len(reps2) == 0
    print("선명도 미달 전체 제외 -> REJECTED 경로: OK")

    print("모든 검증 통과")
