package com.waildscope.backend.domain.detection.dto;

import java.util.List;

/**
 * POST /internal/v1/detections 응답. 정본은 docs/CORE_AI_SYNC.md 4.5.
 *
 * <p><b>전역 {@code ApiResponse} 봉투를 씌우지 않는다.</b> 내부 연동 경로라
 * Core AI 파서가 이 모양을 그대로 기대한다 (CORE_AI_SYNC.md 3.4).
 *
 * <p><b>건별 결과를 돌려주는 이유</b>: 한 건이 잘못됐다고 나머지 499건을 버리면
 * 미등록 장치 하나 때문에 정상 관측이 통째로 유실된다. 배치는 부분 성공을 허용하고,
 * Core AI 는 {@code REJECTED} 인 건만 로그로 확인하면 된다.
 */
public record DetectionIngestResponse(
        int accepted,
        int rejected,
        List<DetectionIngestResult> results
) {

    public static DetectionIngestResponse of(List<DetectionIngestResult> results) {
        int rejected = (int) results.stream()
                .filter(r -> DetectionIngestResult.REJECTED.equals(r.status()))
                .count();
        return new DetectionIngestResponse(results.size() - rejected, rejected, results);
    }
}
