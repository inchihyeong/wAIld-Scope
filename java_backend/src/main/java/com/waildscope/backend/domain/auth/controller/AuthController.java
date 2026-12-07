package com.waildscope.backend.domain.auth.controller;

import com.waildscope.backend.domain.auth.dto.GoogleLoginRequest;
import com.waildscope.backend.domain.auth.dto.LoginResponse;
import com.waildscope.backend.domain.auth.dto.PasswordLoginRequest;
import com.waildscope.backend.domain.auth.service.AuthResult;
import com.waildscope.backend.domain.auth.service.AuthService;
import com.waildscope.backend.domain.user.dto.UserResponse;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.jwt.RefreshTokenCookieFactory;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    // application.yaml 의 app.cookie.refresh-token-name 과 일치해야 한다.
    private static final String REFRESH_COOKIE = "refreshToken";

    private final AuthService authService;
    private final RefreshTokenCookieFactory cookieFactory;

    /** 구글 ID Token 으로 로그인/자동 회원가입 */
    @PostMapping("/google")
    public ResponseEntity<ApiResponse<LoginResponse>> googleLogin(
            @Valid @RequestBody GoogleLoginRequest request) {
        AuthResult result = authService.googleLogin(request.idToken());
        return okWithRefreshCookie(result);
    }

    /**
     * 아이디(이메일)/비밀번호 로그인 — <b>데모·시연 계정 전용</b>.
     *
     * <p>응답은 구글 로그인과 <b>완전히 같습니다</b>(accessToken + Refresh 쿠키).
     * 프론트는 이후 처리를 로그인 방식에 따라 나눌 필요가 없습니다.
     *
     * <p>★ <b>일반 회원가입 경로가 아닙니다.</b> 가입 API 가 없고 계정은 DB 에 직접 넣습니다
     * ({@code docs/migrate_rds_20260805b.sql}). {@code users.password_hash} 가 있는 계정만
     * 이 경로로 들어오며, <b>구글 계정은 그 값이 전부 null 이라 원천적으로 막혀 있습니다.</b>
     *
     * <p>★ <b>실패는 전부 같은 401 입니다</b> — 없는 계정과 틀린 비밀번호를 구분해 주면
     * 이메일을 넣어 보며 어느 계정이 있는지 훑을 수 있습니다.
     */
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginResponse>> passwordLogin(
            @Valid @RequestBody PasswordLoginRequest request) {
        AuthResult result = authService.passwordLogin(request.email(), request.password());
        return okWithRefreshCookie(result);
    }

    /** Refresh Token(쿠키)으로 Access Token 재발급 */
    @PostMapping("/reissue")
    public ResponseEntity<ApiResponse<LoginResponse>> reissue(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        AuthResult result = authService.reissue(refreshToken);
        return okWithRefreshCookie(result);
    }

    /** 로그아웃 — Refresh Token 무효화 + 쿠키 삭제 */
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
        authService.logout(refreshToken);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.clear().toString())
                .body(ApiResponse.success(null));
    }

    private ResponseEntity<ApiResponse<LoginResponse>> okWithRefreshCookie(AuthResult result) {
        LoginResponse body = new LoginResponse(result.accessToken(), UserResponse.from(result.user()));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.create(result.refreshToken()).toString())
                .body(ApiResponse.success(body));
    }
}
