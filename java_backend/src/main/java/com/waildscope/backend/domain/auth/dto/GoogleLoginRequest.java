package com.waildscope.backend.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 앱/React 가 구글 SDK로 받은 ID Token 을 서버로 전달.
 */
public record GoogleLoginRequest(
        @NotBlank(message = "idToken은 필수입니다.")
        String idToken
) {
}
