package com.waildscope.backend.global.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 내부 연동 경로({@code /internal/**})의 Bearer API Key 인증.
 *
 * <p>Core AI 는 사용자 계정이 없다. 일반 유저 JWT 와 완전히 분리된 고정 키를 쓴다
 * (docs/CORE_AI_SYNC.md 3.1). 세 내부 엔드포인트가 같은 키를 공유한다.
 *
 * <p><b>키 비교에 {@code equals} 를 쓰지 않는다.</b> 문자열 비교는 첫 불일치 문자에서
 * 즉시 끝나 응답 시간에 정보가 새어 나온다. 키를 한 글자씩 맞춰가는 타이밍 공격이 가능하므로
 * {@link MessageDigest#isEqual} 로 상수 시간 비교를 한다.
 *
 * <p>키가 비어 있으면 이 경로를 통째로 막는다. 설정 누락이 "인증 없이 열림" 으로
 * 이어지면 아무나 가짜 탐지를 밀어넣을 수 있다 — 조용히 열리는 것보다 조용히 닫히는 편이 안전하다.
 */
@Slf4j
@Component
public class InternalApiKeyFilter extends OncePerRequestFilter {

    private static final String PATH_PREFIX = "/internal/";
    private static final String BEARER = "Bearer ";

    /**
     * 장치 토큰 발급은 이 필터를 타지 않는다 ({@code /internal/v1/devices/{deviceId}/{type}/token}).
     *
     * <p>★ <b>여기는 아예 자격증명이 없다 (2026-07-31).</b> 장치별 API 키를 없애고
     * {@code deviceId} 가 등록돼 있는지만 확인하기로 했다. 공용 고정 키를 요구하면
     * 라파가 그 키를 들고 다녀야 해서, 없애기로 한 "장치에 비밀값 심기" 가 되살아난다.
     *
     * <p>⚠️ <b>그래서 이 경로는 인증 없이 열린다.</b> 네트워크 계층에서 막아야 한다
     * (LIVEKIT_SYNC.md 4.1).
     */
    private static final String DEVICE_TOKEN_SUFFIX = "/token";
    private static final String DEVICE_TOKEN_MARKER = "/devices/";

    /**
     * LiveKit webhook 도 마찬가지로 제외한다. 여기 오는 {@code Authorization} 은
     * <b>LiveKit 이 우리 API 시크릿으로 서명한 JWT</b> 라 고정 키와 대조할 값이 아니다.
     * 검증은 {@code LiveKitWebhookVerifier} 가 한다.
     */
    private static final String LIVEKIT_WEBHOOK_PATH = "/internal/v1/livekit/webhook";

    private final byte[] expectedKey;

    public InternalApiKeyFilter(@Value("${app.internal.api-key:}") String apiKey) {
        this.expectedKey = apiKey == null ? new byte[0] : apiKey.getBytes(StandardCharsets.UTF_8);
        if (expectedKey.length == 0) {
            log.warn("app.internal.api-key 가 비어 있다. /internal/** 은 전부 401 로 막힌다.");
        }
    }

    /** 내부 경로가 아니면 이 필터는 아무 일도 하지 않는다. 일반 API 는 JWT 필터가 처리한다. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !uri.startsWith(PATH_PREFIX) || isDeviceTokenPath(uri) || isLiveKitWebhook(uri);
    }

    /** {@code /internal/v1/robots/{uid}/devices/{type}/token} — 장치별 키라 서비스가 직접 검증한다. */
    private static boolean isDeviceTokenPath(String uri) {
        return uri.contains(DEVICE_TOKEN_MARKER) && uri.endsWith(DEVICE_TOKEN_SUFFIX);
    }

    private static boolean isLiveKitWebhook(String uri) {
        return uri.equals(LIVEKIT_WEBHOOK_PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!isAuthorized(request)) {
            writeUnauthorized(response);
            return;
        }

        // 내부 호출은 사람이 아니라서 userId 가 없다. 시큐리티가 인증됨으로만 보면 되므로
        // principal 에 고정 이름을 넣는다. 권한 판단은 경로(/internal/**)로 이미 끝났다.
        // 컨텍스트 정리는 시큐리티가 요청 단위로 알아서 한다 (JwtAuthenticationFilter 와 동일).
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("core-ai", null,
                        AuthorityUtils.createAuthorityList("ROLE_INTERNAL")));
        chain.doFilter(request, response);
    }

    private boolean isAuthorized(HttpServletRequest request) {
        if (expectedKey.length == 0) {
            return false;
        }
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER)) {
            return false;
        }
        byte[] provided = header.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedKey, provided);
    }

    /**
     * 내부 API 는 응답 봉투를 쓰지 않으므로(3.4) 에러도 평평한 객체로 돌려준다.
     * Core AI 는 어차피 HTTP 상태 코드로 분기한다 — 401 은 재시도 금지다.
     */
    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":\"UNAUTHORIZED\",\"message\":\"invalid internal api key\"}");
    }
}
