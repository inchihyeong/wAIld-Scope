package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

import java.time.LocalDateTime;

/**
 * 내 팀 목록 (API_SPEC.md 2.1). 로그인 직후 화면 분기의 기준이 된다.
 * <p>
 * 상세(3.2)와 달리 팀 생성 시각이 아니라 **내가 합류한 시각**을 준다.
 */
public record TeamSummaryResponse(
        Long id,
        String name,
        String description,
        TeamRole myRole,
        int memberCount,
        int robotCount,
        LocalDateTime joinedAt
) {
}
