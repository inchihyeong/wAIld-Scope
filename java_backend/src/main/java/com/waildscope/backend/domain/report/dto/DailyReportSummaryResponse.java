package com.waildscope.backend.domain.report.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 일일 리포트 목록 한 줄 ({@code GET /reports/daily}). 캘린더·목록 화면용.
 *
 * <p>★ <b>{@code body} 가 없다.</b> 본문이 최대 64KB 라 30일치를 담으면 응답이 2MB 가 되는데,
 * 목록에서 실제로 읽는 건 제목·요약·하이라이트뿐이다. 본문은
 * {@code GET /reports/daily/{date}} 로 한 건씩 가져간다.
 *
 * <p>{@code highlights} 는 여기에도 넣는다 — 캘린더 칸에 "급증" 배지를 띄우려면 필요하고,
 * 하이라이트는 몇 줄짜리라 목록에 실어도 응답이 커지지 않는다.
 */
public record DailyReportSummaryResponse(
        String reportId,
        LocalDate reportDate,
        String title,
        String summary,
        List<Map<String, Object>> highlights,
        LocalDateTime generatedAt
) {
}
