package com.waildscope.backend.domain.auth.service;

import com.waildscope.backend.domain.auth.google.GoogleTokenVerifier;
import com.waildscope.backend.domain.auth.google.GoogleUserInfo;
import com.waildscope.backend.domain.auth.mapper.RefreshTokenMapper;
import com.waildscope.backend.domain.auth.vo.RefreshToken;
import com.waildscope.backend.domain.user.mapper.UserMapper;
import com.waildscope.backend.domain.user.vo.AuthProvider;
import com.waildscope.backend.domain.user.vo.User;
import com.waildscope.backend.domain.user.vo.UserRole;
import com.waildscope.backend.domain.user.vo.UserStatus;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.jwt.JwtProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final GoogleTokenVerifier googleTokenVerifier;
    private final JwtProvider jwtProvider;
    private final UserMapper userMapper;
    private final RefreshTokenMapper refreshTokenMapper;
    private final AppProperties appProperties;
    private final PasswordEncoder passwordEncoder;

    /**
     * 구글 로그인 = 없으면 가입, 있으면 로그인 (Just-In-Time provisioning).
     */
    @Transactional
    public AuthResult googleLogin(String idToken) {
        GoogleUserInfo info = googleTokenVerifier.verify(idToken);

        User user = userMapper.findByProviderAndProviderId(AuthProvider.GOOGLE, info.sub())
                .map(existing -> {
                    userMapper.updateLastLoginAt(existing.getId());
                    return existing;
                })
                .orElseGet(() -> createUser(info));

        return issueTokens(user);
    }

    /**
     * 아이디(이메일)/비밀번호 로그인 — <b>데모·시연 계정 전용</b>.
     *
     * <h2>왜 있나</h2>
     * 로그인 경로가 구글 소셜 하나뿐이라, 시연 자리에서 구글 계정이 없는 사람은 화면을
     * 볼 수 없다. 소셜 로그인은 그대로 두고 <b>비밀번호 경로를 하나 더</b> 붙였다.
     *
     * <h2>★ 켜고 끄는 스위치가 DB 다</h2>
     * {@code users.password_hash} 가 있는 계정만 이 경로로 들어온다. 구글로 가입한 계정은
     * 그 값이 전부 {@code null} 이라 <b>비밀번호를 무엇으로 보내든 매퍼 쿼리에 잡히지 않는다.</b>
     * 설정 플래그를 따로 두지 않은 이유가 이것이다 — 깜빡해서 열리는 사고도,
     * 깜빡해서 안 열리는 사고도 없다. 끄려면 해시를 비우면 된다.
     *
     * <h2>★ 실패 사유를 구분해 주지 않는다</h2>
     * 계정이 없는 것과 비밀번호가 틀린 것이 <b>같은 401</b> 이다. 구분해 주면 이메일을 넣어 보며
     * <b>어느 계정이 존재하는지 훑을 수 있다.</b>
     *
     * <p>성공하면 구글 로그인과 <b>똑같은 토큰</b>을 발급한다 — 이후 경로가 완전히 같아
     * 프론트가 로그인 방식을 기억할 필요가 없다.
     */
    @Transactional
    public AuthResult passwordLogin(String email, String password) {
        String normalizedEmail = email == null ? "" : email.trim().toLowerCase();

        User user = userMapper.findByEmailForPasswordLogin(normalizedEmail)
                .filter(candidate -> passwordEncoder.matches(password, candidate.getPasswordHash()))
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED,
                        "이메일 또는 비밀번호가 올바르지 않습니다."));

        userMapper.updateLastLoginAt(user.getId());
        log.info("비밀번호 로그인: userId={} email={}", user.getId(), normalizedEmail);
        return issueTokens(user);
    }

    /**
     * Refresh Token 으로 Access Token 재발급 (rotation: 기존 refresh 는 무효화).
     */
    @Transactional
    public AuthResult reissue(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "리프레시 토큰이 없습니다.");
        }
        RefreshToken saved = refreshTokenMapper.findByToken(refreshToken)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.UNAUTHORIZED, "유효하지 않은 리프레시 토큰입니다."));

        if (saved.isRevoked() || saved.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException(
                    ErrorCode.UNAUTHORIZED, "만료되었거나 무효화된 리프레시 토큰입니다.");
        }

        User user = userMapper.findById(saved.getUserId())
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.UNAUTHORIZED, "사용자를 찾을 수 없습니다."));

        refreshTokenMapper.revokeByToken(refreshToken); // rotation
        return issueTokens(user);
    }

    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken != null && !refreshToken.isBlank()) {
            refreshTokenMapper.revokeByToken(refreshToken);
        }
    }

    private User createUser(GoogleUserInfo info) {
        User user = User.builder()
                .provider(AuthProvider.GOOGLE)
                .providerId(info.sub())
                .email(info.email())
                .name(info.name() != null ? info.name() : info.email())
                .profileImage(info.picture())
                .role(UserRole.USER)
                .status(UserStatus.ACTIVE)
                .build();
        userMapper.insert(user); // useGeneratedKeys 로 id 채워짐
        // created_at 은 DB DEFAULT 가 채우므로 응답에 담으려면 다시 읽어야 한다
        return userMapper.findById(user.getId())
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.INTERNAL_ERROR, "가입 직후 사용자 조회에 실패했습니다."));
    }

    private AuthResult issueTokens(User user) {
        String accessToken = jwtProvider.createAccessToken(user.getId(), user.getRole().name());

        String refreshToken = generateRefreshToken();
        LocalDateTime expiresAt = LocalDateTime.now()
                .plusSeconds(appProperties.jwt().refreshTokenValiditySeconds());
        refreshTokenMapper.insert(RefreshToken.builder()
                .userId(user.getId())
                .token(refreshToken)
                .expiresAt(expiresAt)
                .revoked(false)
                .build());

        return new AuthResult(accessToken, refreshToken, user);
    }

    private String generateRefreshToken() {
        byte[] bytes = new byte[48];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
