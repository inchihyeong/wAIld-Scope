package com.waildscope.backend.domain.individual.dto;

import com.waildscope.backend.domain.individual.vo.IndividualStatus;

import java.time.LocalDateTime;

/**
 * 개체 목록·상세 항목 (6.1 · 6.3).
 *
 * <p><b>{@code nickname} 은 null 이 정상이다.</b> 빈 문자열로 대체하지 않는다 —
 * 카드 제목은 프론트가 {@code nickname ?? label} 로 고른다.
 *
 * <p>⚠️ <b>{@code firstSeenAt}/{@code lastSeenAt} 도 null 이 될 수 있다.</b>
 * {@code detectionId} 없이 개체만 먼저 만들면(6.2) 연결된 감지가 0건이라 둘 다 비어 있다.
 * FE 명세(VISUALIZATION_DATA_SPEC 2.2)는 이 둘을 null 금지로 적어 두었는데 스키마와 어긋난다 —
 * {@code TODO.md} A-14 에 미결로 올라가 있다. <b>프론트는 null 을 받을 수 있다고 보고 짜야 한다.</b>
 */
public record IndividualSummaryResponse(
        Long id,
        String species,
        String label,
        String nickname,
        IndividualStatus status,
        long seenCount,
        LocalDateTime firstSeenAt,
        LocalDateTime lastSeenAt
) {
}
