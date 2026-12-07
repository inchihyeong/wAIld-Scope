package com.waildscope.backend.domain.detection.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Core AI 피드백 pull 응답. 정본은 docs/other/Java-내부-API-구현-요청-계약.md 2장.
 *
 * <p><b>{@code ApiResponse} 봉투를 씌우지 않는다.</b> 저쪽 파서가 이 모양을 그대로 기대한다 —
 * 탐지 수신({@code POST /internal/v1/detections})과 같은 규칙이다.
 *
 * @param nextSince 다음 호출에 그대로 되돌려줄 커서. <b>inclusive</b> 라 경계 건이 중복돼도 되고,
 *                  Core AI 가 {@code (eventId, status, verifiedAt)} 로 멱등 처리한다.
 *                  <p>★ <b>결과가 비면 받은 {@code since} 를 그대로 돌려준다.</b> null 을 주면
 *                  저쪽 커서가 초기화돼 <b>다음 호출이 처음부터 전부 다시 긁는다.</b>
 * @param hasMore   {@code true} 면 곧바로 {@code nextSince} 로 다시 호출하면 된다.
 */
public record CorrectionsResponse(
        List<CorrectionItem> items,
        LocalDateTime nextSince,
        boolean hasMore
) {
}
