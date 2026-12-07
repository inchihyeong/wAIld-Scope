package com.waildscope.backend.domain.control.vo;

/**
 * 지금 로봇을 잡고 있는 세션. 조회 결과 전용이라 테이블 전체를 담지 않는다.
 *
 * @param userName 조종자 표시명. 강제 회수 응답의 {@code releasedFrom} 이 된다
 */
public record ActiveSession(Long id, Long userId, String userName) {}
