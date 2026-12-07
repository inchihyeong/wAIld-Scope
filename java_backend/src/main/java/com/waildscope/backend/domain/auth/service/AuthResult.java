package com.waildscope.backend.domain.auth.service;

import com.waildscope.backend.domain.user.vo.User;

/**
 * 로그인/재발급 결과. accessToken 은 body로, refreshToken 은 쿠키로 나간다.
 */
public record AuthResult(
        String accessToken,
        String refreshToken,
        User user
) {
}
