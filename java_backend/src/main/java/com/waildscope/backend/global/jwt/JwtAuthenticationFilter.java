package com.waildscope.backend.global.jwt;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Authorization: Bearer &lt;accessToken&gt; 헤더를 읽어 SecurityContext 에 인증을 채운다.
 * 토큰이 없거나 유효하지 않으면 인증 없이 통과시키고, 보호 엔드포인트는 시큐리티가 401 처리한다.
 *
 * <p><b>{@code /internal/**} 은 건드리지 않는다.</b> 그 경로는 Core AI 가 쓰는 고정 API Key 로
 * {@code InternalApiKeyFilter} 가 이미 인증을 끝낸다. 그런데 두 방식이 헤더를 공유해서
 * ({@code Authorization: Bearer ...}) 여기서 API Key 를 JWT 로 파싱하려다 실패하고,
 * catch 절의 {@code clearContext()} 가 <b>방금 세팅된 내부 인증을 지워버린다.</b>
 * 그러면 키가 맞는데도 401 이 난다 — 경로로 잘라내는 게 확실하다.
 */
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String INTERNAL_PREFIX = "/internal/";

    private final JwtProvider jwtProvider;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith(INTERNAL_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            String token = header.substring(BEARER_PREFIX.length());
            try {
                Authentication authentication = jwtProvider.parse(token);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (Exception e) {
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }
}
