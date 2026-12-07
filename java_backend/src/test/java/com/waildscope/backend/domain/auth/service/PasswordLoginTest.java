package com.waildscope.backend.domain.auth.service;

import com.waildscope.backend.domain.auth.mapper.RefreshTokenMapper;
import com.waildscope.backend.domain.auth.google.GoogleTokenVerifier;
import com.waildscope.backend.domain.user.mapper.UserMapper;
import com.waildscope.backend.domain.user.vo.AuthProvider;
import com.waildscope.backend.domain.user.vo.User;
import com.waildscope.backend.domain.user.vo.UserRole;
import com.waildscope.backend.domain.user.vo.UserStatus;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.jwt.JwtProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 데모용 비밀번호 로그인. <b>틀리면 그대로 인증 우회가 되는 것들</b>만 본다 —
 * 구글 계정 차단, 실패 사유 은닉, 해시 대조.
 *
 * <p>★ <b>{@code PasswordEncoder} 는 목이 아니라 진짜 BCrypt 다.</b> 목으로 세우면
 * "대조한다" 는 사실만 확인되고 <b>정말로 틀린 비밀번호를 걸러내는지</b>는 검증되지 않는다.
 */
@ExtendWith(MockitoExtension.class)
class PasswordLoginTest {

    private static final String EMAIL = "test@waildscope.com";
    private static final String PASSWORD = "test1234!";

    @Mock GoogleTokenVerifier googleTokenVerifier;
    @Mock JwtProvider jwtProvider;
    @Mock UserMapper userMapper;
    @Mock RefreshTokenMapper refreshTokenMapper;
    @Mock AppProperties appProperties;

    private final PasswordEncoder encoder = new BCryptPasswordEncoder();

    private AuthService service() {
        return new AuthService(googleTokenVerifier, jwtProvider, userMapper,
                refreshTokenMapper, appProperties, encoder);
    }

    private User demoUser() {
        return User.builder()
                .id(131L)
                .provider(AuthProvider.LOCAL)
                .providerId("local-test-account")
                .email(EMAIL)
                .passwordHash(encoder.encode(PASSWORD))
                .name("테스트 계정")
                .role(UserRole.USER)
                .status(UserStatus.ACTIVE)
                .build();
    }

    private void tokenIssuingWorks() {
        given(jwtProvider.createAccessToken(anyLong(), any())).willReturn("access-token");
        given(appProperties.jwt()).willReturn(
                new AppProperties.Jwt("secret-not-used-here", 1800, 1209600));
    }

    @Test
    @DisplayName("맞는 비밀번호면 로그인되고 구글 로그인과 같은 토큰이 나온다")
    void succeedsWithCorrectPassword() {
        given(userMapper.findByEmailForPasswordLogin(EMAIL)).willReturn(Optional.of(demoUser()));
        tokenIssuingWorks();

        AuthResult result = service().passwordLogin(EMAIL, PASSWORD);

        assertThat(result.accessToken()).isEqualTo("access-token");
        assertThat(result.user().getId()).isEqualTo(131L);
        verify(userMapper).updateLastLoginAt(131L);
    }

    /** ★ 진짜 BCrypt 로 대조하므로 이 테스트가 실제 방어를 확인한다. */
    @Test
    @DisplayName("★ 틀린 비밀번호는 401 이고 토큰을 만들지 않는다")
    void rejectsWrongPassword() {
        given(userMapper.findByEmailForPasswordLogin(EMAIL)).willReturn(Optional.of(demoUser()));

        assertThatThrownBy(() -> service().passwordLogin(EMAIL, "wrong-password"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.UNAUTHORIZED);

        verify(refreshTokenMapper, never()).insert(any());
        verify(userMapper, never()).updateLastLoginAt(anyLong());
    }

    /**
     * ★★ 이 테스트가 이 파일의 이유다.
     *
     * <p>구글로 가입한 계정은 {@code password_hash} 가 없다. 매퍼 쿼리가
     * {@code IS NOT NULL} 로 걸러 <b>애초에 후보로 올라오지 않는다</b> —
     * 그 조건이 빠지면 해시가 {@code null} 인 채 대조로 넘어가고, 인코더에 따라
     * 예외가 나거나 최악의 경우 통과할 수 있다.
     */
    @Test
    @DisplayName("★ 구글 계정은 비밀번호 로그인 대상이 아니다 (매퍼가 걸러 낸다)")
    void googleAccountCannotUsePasswordPath() {
        // 해시가 없는 계정은 매퍼가 빈 결과를 준다
        given(userMapper.findByEmailForPasswordLogin("google-user@gmail.com"))
                .willReturn(Optional.empty());

        assertThatThrownBy(() -> service().passwordLogin("google-user@gmail.com", "anything"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.UNAUTHORIZED);

        verify(refreshTokenMapper, never()).insert(any());
    }

    /**
     * ★ 없는 계정과 틀린 비밀번호가 <b>같은 메시지</b>여야 한다.
     * 다르면 이메일을 넣어 보며 어느 계정이 존재하는지 훑을 수 있다.
     */
    @Test
    @DisplayName("★ 없는 계정과 틀린 비밀번호의 응답이 같다 (계정 존재 여부 은닉)")
    void hidesWhetherAccountExists() {
        given(userMapper.findByEmailForPasswordLogin("nobody@example.com"))
                .willReturn(Optional.empty());
        given(userMapper.findByEmailForPasswordLogin(EMAIL))
                .willReturn(Optional.of(demoUser()));

        String noSuchAccount = assertThatThrownBy(
                () -> service().passwordLogin("nobody@example.com", "whatever"))
                .isInstanceOf(BusinessException.class)
                .actual().getMessage();

        String wrongPassword = assertThatThrownBy(
                () -> service().passwordLogin(EMAIL, "wrong"))
                .isInstanceOf(BusinessException.class)
                .actual().getMessage();

        assertThat(noSuchAccount).isEqualTo(wrongPassword);
    }

    /** 시연 자리에서 손으로 치다 대문자·공백이 섞여 로그인이 안 되는 일을 막는다. */
    @Test
    @DisplayName("이메일의 대소문자와 앞뒤 공백을 정규화한다")
    void normalizesEmail() {
        given(userMapper.findByEmailForPasswordLogin(EMAIL)).willReturn(Optional.of(demoUser()));
        tokenIssuingWorks();

        service().passwordLogin("  TEST@Waildscope.com  ", PASSWORD);

        ArgumentCaptor<String> email = ArgumentCaptor.forClass(String.class);
        verify(userMapper).findByEmailForPasswordLogin(email.capture());
        assertThat(email.getValue()).isEqualTo(EMAIL);
    }

    @Test
    @DisplayName("이메일이 null 이어도 터지지 않고 401 이다")
    void handlesNullEmail() {
        given(userMapper.findByEmailForPasswordLogin("")).willReturn(Optional.empty());

        assertThatThrownBy(() -> service().passwordLogin(null, "whatever"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.UNAUTHORIZED);
    }
}
