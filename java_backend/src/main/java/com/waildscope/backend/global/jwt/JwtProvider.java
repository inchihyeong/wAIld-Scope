package com.waildscope.backend.global.jwt;

import com.waildscope.backend.global.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * Access Token(JWT) 발급 및 검증. HS256 대칭키 서명.
 * Refresh Token 은 JWT 가 아니라 DB에 저장하는 불투명 문자열이므로 여기서 다루지 않는다.
 */
@Component
public class JwtProvider {

    private final SecretKey key;
    private final long accessTokenValiditySeconds;

    /** HS256 최소 키 길이. jjwt 도 이보다 짧으면 거부하지만, 메시지를 알아볼 수 있게 먼저 막는다. */
    private static final int MIN_SECRET_BYTES = 32;

    public JwtProvider(AppProperties props) {
        String secret = props.jwt().secret();

        // ★ 기동을 막는 게 목적이다. 예전엔 yaml 에 개발용 키가 기본값으로 박혀 있어서,
        //   JWT_SECRET 을 빠뜨린 환경이 "공개된 키로 서명하는" 상태로 조용히 떴다.
        //   그 키를 아는 사람은 아무 userId 로나 액세스 토큰을 만들 수 있다.
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT_SECRET 이 설정되지 않았습니다. .env 또는 환경변수에 넣어 주세요 "
                            + "(생성: openssl rand -base64 48). 기본값은 일부러 두지 않았습니다.");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT_SECRET 이 너무 짧습니다. HS256 은 최소 " + MIN_SECRET_BYTES
                            + "바이트가 필요한데 " + keyBytes.length + "바이트입니다.");
        }

        this.key = Keys.hmacShaKeyFor(keyBytes);
        this.accessTokenValiditySeconds = props.jwt().accessTokenValiditySeconds();
    }

    public String createAccessToken(Long userId, String role) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("role", role)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessTokenValiditySeconds)))
                .signWith(key)
                .compact();
    }

    /**
     * 토큰을 검증하고 Spring Security 인증 객체를 만든다.
     * 서명/만료가 잘못되면 예외를 던진다(필터에서 잡아 무인증 처리).
     */
    public Authentication parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();

        Long userId = Long.valueOf(claims.getSubject());
        String role = claims.get("role", String.class);
        List<SimpleGrantedAuthority> authorities =
                List.of(new SimpleGrantedAuthority("ROLE_" + role));

        return new UsernamePasswordAuthenticationToken(userId, null, authorities);
    }
}
