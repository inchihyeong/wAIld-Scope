package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

import java.time.LocalDateTime;

/**
 * 팀 생성·상세·수정 응답 (API_SPEC.md 3.1 / 3.2 / 3.3).
 * <p>
 * `myRole` 은 UI 분기용이다. 앱은 이 값으로 초대·등록 버튼 노출을 정한다.
 * 목록(2.1)은 `createdAt` 대신 `joinedAt` 을 주므로 {@link TeamSummaryResponse} 를 쓴다.
 */
public record TeamResponse(
        Long id,
        String name,
        String description,
        TeamRole myRole,
        int memberCount,
        int robotCount,
        LocalDateTime createdAt
) {
}
