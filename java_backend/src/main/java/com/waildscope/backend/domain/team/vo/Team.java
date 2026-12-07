package com.waildscope.backend.domain.team.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** teams 테이블에 대응하는 POJO. MyBatis 가 기본 생성자로 만든 뒤 값을 채운다. */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Team {
    private Long id;
    private String name;
    private String description;
    private Long createdBy;
    private String joinCode;          // 초대 코드로 가입 신청받는 재사용 코드. null 이면 코드 가입 비활성
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}
