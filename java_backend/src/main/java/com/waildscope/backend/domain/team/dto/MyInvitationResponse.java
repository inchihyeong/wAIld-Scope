package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

import java.time.LocalDateTime;

/**
 * 내가 받은 초대 (API_SPEC.md 2.2).
 * 만료됐거나 이미 응답한 초대는 포함하지 않는다.
 */
public record MyInvitationResponse(
        Long id,
        Long teamId,
        String teamName,
        String inviterName,
        TeamRole role,
        LocalDateTime createdAt,
        LocalDateTime expiresAt
) {
}
