package com.waildscope.backend.domain.team.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 팀 생성 (API_SPEC.md 3.1). 생성자는 자동으로 OWNER 가 된다. */
public record CreateTeamRequest(
        @NotBlank(message = "팀 이름은 필수입니다.")
        @Size(max = 100, message = "팀 이름은 100자 이하여야 합니다.")
        String name,

        @Size(max = 500, message = "팀 소개는 500자 이하여야 합니다.")
        String description
) {
}
