package com.waildscope.backend.global.jwt;

import com.waildscope.backend.global.config.AppProperties;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Refresh Token 을 httpOnly 쿠키로 만들거나 삭제한다.
 * secure / sameSite / domain / path 는 application.yaml(app.cookie.*)에서 제어.
 */
@Component
public class RefreshTokenCookieFactory {

    private final AppProperties.Cookie cookie;
    private final long maxAgeSeconds;

    public RefreshTokenCookieFactory(AppProperties props) {
        this.cookie = props.cookie();
        this.maxAgeSeconds = props.jwt().refreshTokenValiditySeconds();
    }

    public ResponseCookie create(String token) {
        return build(token, maxAgeSeconds);
    }

    /** 로그아웃 시 즉시 만료시키는 쿠키 */
    public ResponseCookie clear() {
        return build("", 0);
    }

    private ResponseCookie build(String value, long maxAge) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(cookie.refreshTokenName(), value)
                .httpOnly(true)
                .secure(cookie.secure())
                .path(cookie.path())
                .maxAge(maxAge)
                .sameSite(cookie.sameSite());
        if (cookie.domain() != null && !cookie.domain().isBlank()) {
            builder.domain(cookie.domain());
        }
        return builder.build();
    }
}
