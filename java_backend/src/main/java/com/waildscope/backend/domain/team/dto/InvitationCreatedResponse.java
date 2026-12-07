package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

import java.time.LocalDateTime;

/** 초대 생성 응답 (API_SPEC.md 3.6). 만료 기본값 7일. */
public record InvitationCreatedResponse(
        Long id,
        String email,
        TeamRole role,
        LocalDateTime expiresAt
) {
}
