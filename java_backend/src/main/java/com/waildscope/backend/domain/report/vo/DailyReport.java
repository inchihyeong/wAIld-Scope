package com.waildscope.backend.domain.report.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * {@code daily_reports} 한 행. MyBatis 가 기본 생성자로 만든 뒤 값을 채운다.
 *
 * <p>★ <b>{@code highlights} 를 JSON 문자열 그대로 들고 다닌다.</b> 우리는 이 값을 해석하지 않고
 * 프론트에 전달만 하므로, 저장·조회 경로에서 파싱할 이유가 없다 —
 * 응답을 만들 때 한 번만 {@code List<Map>} 으로 되돌린다.
 *
 * @param body <b>목록 조회에서는 채우지 않는다.</b> 64KB × 30일이면 응답이 2MB 다
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DailyReport {

    private Long id;

    /** Core AI 멱등 키. <b>우리 저장 키는 {@link #reportDate} 다</b> — 스키마 주석 참고. */
    private String reportId;

    /** KST 기준 집계일. 시각이 아니라 날짜라 변환하지 않는다. */
    private LocalDate reportDate;

    private Integer schemaVersion;
    private LocalDateTime generatedAt;
    private String model;
    private String language;
    private String title;
    private String summary;

    /** 정형 마크다운 6섹션. 목록 조회에서는 {@code null} 이다. */
    private String body;

    /** {@code [{type, text}]} JSON 문자열. 어휘를 검증하지 않는다. */
    private String highlights;

    private LocalDateTime receivedAt;
    private LocalDateTime updatedAt;
}
