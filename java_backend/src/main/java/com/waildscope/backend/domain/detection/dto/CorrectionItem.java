package com.waildscope.backend.domain.detection.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

/**
 * Core AI 로 돌려주는 검수 결과 1건. 정본은 docs/other/Java-내부-API-구현-요청-계약.md 2장.
 *
 * <p><b>{@code eventId} 로 식별한다.</b> 우리 내부 PK 를 주면 저쪽이 매칭할 방법이 없다 —
 * Core AI 가 아는 키는 자기가 보낸 {@code eventId}({@code detections.source_event_id}) 뿐이다.
 *
 * <p>{@code correctedSpecies} 는 {@code CORRECTED} 일 때만 값이 있다.
 * {@code VERIFIED}(AI 가 맞았다)·{@code FALSE_POSITIVE}(동물이 아니었다) 는 고칠 종이 없다.
 * 그래서 <b>null 이면 필드를 아예 빼고 내보낸다</b> — 계약 예시가 그 모양이다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CorrectionItem(
        String eventId,
        String verificationStatus,
        String correctedSpecies,
        LocalDateTime verifiedAt
) {
}
