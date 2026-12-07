package com.waildscope.backend.domain.user.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * users 테이블에 대응하는 평범한 POJO (JPA 엔티티 아님).
 * MyBatis가 기본 생성자로 만든 뒤 값을 채우므로 @NoArgsConstructor 필수.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class User {
    private Long id;
    private AuthProvider provider;     // GOOGLE
    private String providerId;         // 구글 sub
    private String email;
    /**
     * 데모·시연 계정 전용 BCrypt 해시. <b>구글 계정은 전부 {@code null}</b> 이다.
     *
     * <p>★ <b>이 값의 존재가 곧 "비밀번호 로그인 허용" 스위치</b>다 — 별도 설정 플래그를
     * 두지 않았다. 설정을 깜빡해서 열리는 사고도, 깜빡해서 안 열리는 사고도 없앤다.
     *
     * <p>⚠️ 응답 DTO({@code UserResponse})는 필드를 명시적으로 나열하므로 이 값이 새지 않는다.
     * 새 응답 DTO 를 만들 때 {@code User} 를 통째로 반환하지 말 것.
     */
    private String passwordHash;
    private String name;
    private String profileImage;
    private UserRole role;             // USER, ADMIN
    private UserStatus status;         // ACTIVE, SUSPENDED, WITHDRAWN
    private LocalDateTime lastLoginAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}
