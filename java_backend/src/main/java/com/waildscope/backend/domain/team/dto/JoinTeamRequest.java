package com.waildscope.backend.domain.team.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 초대 코드로 팀 가입 신청. 코드는 팀 관리자가 발급해 공유한 값이다. */
public record JoinTeamRequest(
        @NotBlank(message = "초대 코드는 필수입니다.")
        @Size(max = 16, message = "초대 코드가 올바르지 않습니다.")
        String code
) {
}
