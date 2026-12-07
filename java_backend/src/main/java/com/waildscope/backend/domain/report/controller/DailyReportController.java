package com.waildscope.backend.domain.report.controller;

import com.waildscope.backend.domain.report.dto.DailyReportResponse;
import com.waildscope.backend.domain.report.dto.DailyReportSummaryResponse;
import com.waildscope.backend.domain.report.service.DailyReportService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.ListResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 일일 리포트 조회. 화면 요구는 docs/CORE_AI_GOLD_API_HANDOFF.md 2.6.
 *
 * <p>★ <b>{@code teamId} 를 받지 않는다</b> (2026-08-05 결정). Core AI 가 리포트를
 * <b>전역 1건</b>으로 만들고 지금 로봇이 1대라 전역 = 팀 하나이기 때문이다.
 * ⚠️ <b>팀이 둘이 되는 순간 남의 팀 관측이 섞인 리포트가 나간다</b> —
 * 그때 저장에 {@code team_id} 를 추가하고 여기에 필터를 넣어야 한다. 로그인은 필요하다.
 *
 * <p>★ <b>단건과 목록의 경로를 나눴다</b>(핸드오프는 같은 경로에 {@code ?date=} 와
 * {@code ?from=&to=} 를 겹쳐 뒀다). 이유는 <b>목록에 {@code body} 를 담지 않기 때문</b>이다 —
 * 본문이 최대 64KB 라 30일치면 응답이 2MB 다. 경로가 같으면 파라미터에 따라 응답 모양이
 * 달라지는데, 그게 눈에 안 보여 프론트가 목록에서 {@code body} 를 기대하게 된다.
 */
@RestController
@RequestMapping("/api/v1/reports/daily")
@RequiredArgsConstructor
public class DailyReportController {

    private final DailyReportService dailyReportService;

    /**
     * 리포트 목록 (캘린더·목록 화면). <b>{@code body} 가 없다.</b>
     *
     * <p>최근 날짜부터 준다. {@code from}/{@code to} 는 <b>KST 집계일</b>이고 양끝을 포함한다.
     * 생략하면 전체에서 최근 {@code limit} 건이다.
     *
     * @param limit 기본 30, 최대 366
     */
    @GetMapping
    public ApiResponse<ListResponse<DailyReportSummaryResponse>> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer limit) {

        return ApiResponse.success(ListResponse.of(dailyReportService.list(from, to, limit)));
    }

    /**
     * 하루치 상세. <b>{@code body}(정형 마크다운 6섹션)가 들어 있는 유일한 응답</b>이다.
     *
     * <p>없으면 <b>404 {@code REPORT_NOT_FOUND}</b> 다. 빈 응답을 주면 프론트가 빈 마크다운을
     * 렌더링해 <b>"리포트가 없는 날"(정상)과 "본문이 비어 온 날"(장애)이 화면에서 같아진다.</b>
     *
     * <p>{@code date} 는 <b>KST 집계일</b>이다 ({@code 2026-08-03}). UTC 시각이 아니다.
     */
    @GetMapping("/{date}")
    public ApiResponse<DailyReportResponse> detail(
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ApiResponse.success(dailyReportService.getByDate(date));
    }
}
