package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

/** 팀원 권한 변경 응답 (API_SPEC.md 3.8). */
public record MemberRoleResponse(
        Long userId,
        TeamRole role
) {
}
