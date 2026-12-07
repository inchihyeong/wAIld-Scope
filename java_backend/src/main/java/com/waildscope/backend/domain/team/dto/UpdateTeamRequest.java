package com.waildscope.backend.domain.team.dto;

import jakarta.validation.constraints.Size;

/**
 * 팀 수정 (API_SPEC.md 3.3). PATCH 라 **변경할 필드만** 보낸다.
 * null 인 필드는 건드리지 않는다 (매퍼의 동적 SQL 이 처리).
 */
public record UpdateTeamRequest(
        @Size(min = 1, max = 100, message = "팀 이름은 1~100자여야 합니다.")
        String name,

        @Size(max = 500, message = "팀 소개는 500자 이하여야 합니다.")
        String description
) {
}
