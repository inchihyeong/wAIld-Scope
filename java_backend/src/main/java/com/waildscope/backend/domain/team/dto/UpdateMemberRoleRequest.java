package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;
import jakarta.validation.constraints.NotNull;

/** 팀원 권한 변경 (API_SPEC.md 3.8, OWNER 전용). */
public record UpdateMemberRoleRequest(
        @NotNull(message = "role 은 필수입니다. (OWNER / MEMBER)")
        TeamRole role
) {
}
