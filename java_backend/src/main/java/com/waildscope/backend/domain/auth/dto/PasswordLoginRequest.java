package com.waildscope.backend.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 아이디(이메일)/비밀번호 로그인 요청 — <b>데모·시연 계정 전용</b>.
 *
 * <p>회원가입 요청이 아니다. 서버에 가입 API 가 없고, 계정은 DB 에 직접 넣는다
 * ({@code docs/migrate_rds_20260805b.sql}).
 *
 * @param email    대소문자·앞뒤 공백은 서버가 정규화한다 — 시연 자리에서 손으로 치다
 *                 대문자가 섞여 로그인이 안 되는 일을 막는다
 * @param password 길이만 본다. <b>복잡도 규칙을 걸지 않는다</b> — 가입 경로가 없어
 *                 여기서 정책을 강제할 대상이 없고, 시연 계정 비밀번호는 사람이 DB 에 직접 넣는다
 */
public record PasswordLoginRequest(

        @NotBlank(message = "이메일은 필수입니다.")
        @Size(max = 255)
        String email,

        @NotBlank(message = "비밀번호는 필수입니다.")
        @Size(max = 100)
        String password
) {
}
