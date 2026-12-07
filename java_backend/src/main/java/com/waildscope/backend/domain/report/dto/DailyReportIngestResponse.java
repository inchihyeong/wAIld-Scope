package com.waildscope.backend.domain.report.dto;

import java.time.LocalDate;

/**
 * 일일 리포트 수신 결과. <b>응답 봉투를 씌우지 않는다</b> (계약 0장 — 탐지 수신·Gold 와 같다).
 *
 * @param result {@code CREATED} 또는 {@code UPDATED}. 저쪽이 "덮어썼는지" 를 로그로 확인한다.
 *               ⚠️ <b>affected rows 로 판단하지 않는다</b> — Connector/J 가 기본으로
 *               "매칭된 행 수" 를 돌려줘 재전송에도 1 이 나온다. upsert <b>전</b> 조회로 가른다
 */
public record DailyReportIngestResponse(
        String reportId,
        LocalDate reportDate,
        String result
) {

    public static final String CREATED = "CREATED";
    public static final String UPDATED = "UPDATED";
}
