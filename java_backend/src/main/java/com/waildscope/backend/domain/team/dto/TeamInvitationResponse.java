package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

import java.time.LocalDateTime;

/**
 * 팀의 대기 중인 초대 목록 (API_SPEC.md 3.5, OWNER 전용).
 * 받은 사람 기준인 2.2 와 달리 **보낸 팀 기준**이라 대상 이메일을 준다.
 */
public record TeamInvitationResponse(
        Long id,
        String email,
        TeamRole role,
        String inviterName,
        LocalDateTime createdAt,
        LocalDateTime expiresAt
) {
}
