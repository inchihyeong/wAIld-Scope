package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 팀원 초대 (API_SPEC.md 3.6, OWNER 전용).
 * 가입 여부와 무관하게 이메일로 초대한다. 미가입자는 가입 후 2.2 에서 초대를 보게 된다.
 */
public record CreateInvitationRequest(
        @NotBlank(message = "이메일은 필수입니다.")
        @Email(message = "이메일 형식이 올바르지 않습니다.")
        @jakarta.validation.constraints.Size(max = 255, message = "이메일은 255자 이하여야 합니다.")
        String email,

        @NotNull(message = "role 은 필수입니다. (OWNER / MEMBER)")
        TeamRole role
) {
}
