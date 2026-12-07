package com.waildscope.backend.domain.report.controller;

import com.waildscope.backend.domain.report.dto.DailyReportIngestRequest;
import com.waildscope.backend.domain.report.dto.DailyReportIngestResponse;
import com.waildscope.backend.domain.report.service.DailyReportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Core AI Airflow → 일일 리포트 수신. 정본은
 * docs/other/Java-내부-API-구현-요청-계약.md 3장.
 *
 * <p><b>인증은 공용 내부 API Key</b>({@code InternalApiKeyFilter}) — Gold 스냅샷·감지 백필과
 * 같은 키다. 경로가 {@code /internal/} 로 시작하므로 필터가 자동으로 잡는다.
 *
 * <p><b>응답 봉투를 씌우지 않는다</b> (계약 0장). 평평한 객체를 그대로 준다.
 *
 * <p>★ <b>본문이 camelCase 다.</b> 같은 문서·같은 키로 오는 Gold 스냅샷은 snake_case 라
 * 헷갈리기 쉽다 — 잘못 짜면 전 필드가 null 로 들어온다.
 */
@RestController
@RequestMapping("/internal/v1/core-ai/daily-reports")
@RequiredArgsConstructor
public class InternalDailyReportController {

    private final DailyReportService dailyReportService;

    /**
     * 리포트 수신. Airflow 가 매일 <b>08:30 KST</b> 에 전일치를 1건 보낸다.
     *
     * <p>★ <b>같은 날짜 재전송은 덮어쓴다</b> — Gold 스냅샷(409)과 정반대다.
     * 리포트는 다시 생성한 최신본이 유효하고, <b>409 로 거절하면 Airflow 재시도 루프에 갇힌다</b>
     * (계약 0장). 신규인지 갱신인지는 응답 {@code result} 로 알려 준다.
     *
     * <p>★ <b>{@code highlights[].type} 어휘를 검증하지 않는다.</b> 계약이 확장 가능하다고
     * 못 박았고, enum 으로 받으면 새 type 이 나오는 순간 리포트가 400 으로 튕긴다 —
     * Airflow 는 4xx 를 재시도하지 않으므로 <b>그날 리포트가 영영 유실된다.</b>
     */
    @PostMapping
    public DailyReportIngestResponse receive(@Valid @RequestBody DailyReportIngestRequest request) {
        return dailyReportService.ingest(request);
    }
}
