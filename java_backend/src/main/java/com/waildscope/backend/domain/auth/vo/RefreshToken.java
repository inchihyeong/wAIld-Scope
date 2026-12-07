package com.waildscope.backend.domain.auth.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * refresh_tokens 테이블에 대응하는 POJO.
 * 토큰 값은 JWT가 아니라 서버가 발급한 불투명(opaque) 랜덤 문자열이며,
 * revoked 플래그로 로그아웃/강제 만료를 처리한다.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefreshToken {
    private Long id;
    private Long userId;
    private String token;
    private LocalDateTime expiresAt;
    private boolean revoked;
    private LocalDateTime createdAt;
}
