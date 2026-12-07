package com.waildscope.backend.domain.auth.dto;

import com.waildscope.backend.domain.user.dto.UserResponse;

/**
 * 로그인/재발급 응답 data.
 * refreshToken 은 body에 담지 않고 httpOnly 쿠키로 내려간다.
 */
public record LoginResponse(
        String accessToken,
        UserResponse user
) {
}
