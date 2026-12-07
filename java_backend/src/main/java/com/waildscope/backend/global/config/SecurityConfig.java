package com.waildscope.backend.global.config;

import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.jwt.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
// Spring Boot 4 는 Jackson 3 을 쓴다. com.fasterxml.jackson.* 이 아니라 tools.jackson.* 이다.
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final InternalApiKeyFilter internalApiKeyFilter;
    private final ObjectMapper objectMapper;

    /**
     * 데모·시연 계정의 비밀번호 대조에만 쓴다 ({@code POST /api/v1/auth/login}).
     *
     * <p>일반 회원가입 경로가 없으므로 <b>해시를 만드는 코드도 서버에 없다</b> —
     * 계정은 DB 에 직접 넣는다({@code docs/migrate_rds_20260805b.sql}).
     *
     * <p>BCrypt 를 쓰는 이유는 <b>대조 시간이 비밀번호 길이에 비례하지 않아</b>
     * 타이밍으로 값을 떠볼 수 없기 때문이다. 문자열 비교로 대신하면 안 된다.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                // CorsConfig 의 CorsConfigurationSource 빈을 자동으로 사용
                .cors(Customizer.withDefaults())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 로그인/재발급/로그아웃은 토큰 없이 접근 가능
                        .requestMatchers("/api/v1/auth/**").permitAll()
                        // API 문서. 개발 편의용이라 열어 둔다 — 배포 시에는 막거나 인증을 걸 것
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/actuator/health/**").permitAll()
                        // 장치(라파·젯슨) LiveKit 토큰 발급. ★ 아래 /internal/** 규칙보다 먼저 와야 한다.
                        //
                        // ⚠️ 여기는 정말로 인증이 없다 (2026-07-31). 장치별 API 키를 없애고
                        // deviceId 가 등록돼 있는지만 확인한다 — deviceId 는 감지 페이로드·S3 키·
                        // 로그에 드러나는 공개값이라 비밀번호 역할을 못 한다.
                        // 네트워크 계층(보안그룹·WAF)에서 막아야 한다. LIVEKIT_SYNC.md 4.1 참조.
                        .requestMatchers(HttpMethod.POST, "/internal/v1/devices/*/*/token").permitAll()
                        // LiveKit webhook. 마찬가지로 permitAll 이지만 무방비가 아니다 —
                        // LiveKitWebhookVerifier 가 LiveKit 이 우리 시크릿으로 서명한 JWT 를 확인한다.
                        // LiveKit Cloud 가 우리 서버를 호출하는 방향이라 이 경로는 인터넷에 열려야 한다.
                        .requestMatchers(HttpMethod.POST, "/internal/v1/livekit/webhook").permitAll()
                        // 내부 연동(Core AI). 유저 JWT 가 아니라 고정 API Key 로 InternalApiKeyFilter 가 막는다.
                        // 여기서 authenticated() 로 두는 이유는, 키 검증을 통과한 요청만
                        // SecurityContext 가 채워져 들어오기 때문이다 — 필터가 없으면 전부 401 이다.
                        .requestMatchers("/internal/**").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint(this::writeUnauthorized))
                .addFilterBefore(internalApiKeyFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }


    /**
     * 시큐리티가 막은 요청(401)도 GlobalExceptionHandler 와 같은 봉투로 내려준다.
     * 필터 단계라 @RestControllerAdvice 가 잡지 못하므로 여기서 직접 쓴다.
     */
    private void writeUnauthorized(jakarta.servlet.http.HttpServletRequest request,
                                   jakarta.servlet.http.HttpServletResponse response,
                                   org.springframework.security.core.AuthenticationException ex)
            throws java.io.IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(ErrorCode.UNAUTHORIZED));
    }
}
