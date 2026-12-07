package com.waildscope.backend.domain.report.service;

import com.waildscope.backend.domain.report.dto.DailyReportIngestRequest;
import com.waildscope.backend.domain.report.dto.DailyReportIngestResponse;
import com.waildscope.backend.domain.report.dto.DailyReportResponse;
import com.waildscope.backend.domain.report.dto.DailyReportSummaryResponse;
import com.waildscope.backend.domain.report.mapper.DailyReportMapper;
import com.waildscope.backend.domain.report.vo.DailyReport;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * Core AI 일일 리포트 수신·조회. 정본은 docs/other/Java-내부-API-구현-요청-계약.md 3장.
 *
 * <h2>재전송은 덮어쓴다 — Gold 스냅샷과 정반대다</h2>
 * Gold 는 같은 {@code gold_run_id} 로 다른 내용이 오면 <b>409</b> 다. 스냅샷은 한 시점의 사실이라
 * 조용히 갈리면 어느 쪽이 맞는지 아무도 모르게 되기 때문이다. 리포트는 반대로
 * <b>다시 생성한 최신본이 유효하다</b>(계약 3장). 여기서 409 를 주면 Airflow 재시도 루프에 갇힌다.
 *
 * <h2>내용을 해석하지 않는다</h2>
 * 수치는 <b>LLM 이 아니라 Core AI 코드</b>가 Gold 쿼리 결과를 템플릿에 채운 값이라
 * 숫자 할루시네이션이 구조적으로 불가능하다 — 우리가 검산할 이유가 없다.
 * {@code highlights} 도 어휘를 검증하지 않고 받은 그대로 저장·전달한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DailyReportService {

    /** 지금 받는 계약 버전. */
    private static final int SUPPORTED_SCHEMA_VERSION = 1;

    /** 목록 기본·최대 건수. 캘린더가 한 화면에 두 달을 넘기지 않는다. */
    private static final int DEFAULT_LIMIT = 30;
    private static final int MAX_LIMIT = 366;

    private static final TypeReference<List<Map<String, Object>>> HIGHLIGHTS =
            new TypeReference<>() {
            };

    private final DailyReportMapper dailyReportMapper;
    private final ObjectMapper objectMapper;

    @Transactional
    public DailyReportIngestResponse ingest(DailyReportIngestRequest request) {
        if (!Integer.valueOf(SUPPORTED_SCHEMA_VERSION).equals(request.schemaVersion())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "지원하지 않는 schemaVersion 입니다: " + request.schemaVersion()
                            + " (지원: " + SUPPORTED_SCHEMA_VERSION + ")");
        }

        // ★ upsert 의 affected rows 로 가르지 않는다 - Connector/J 가 "매칭된 행 수" 를
        //   돌려줘서 내용이 같은 재전송에도 1 이 나온다.
        boolean existed = dailyReportMapper.existsByDate(request.reportDate());

        dailyReportMapper.upsert(DailyReport.builder()
                .reportId(request.reportId())
                .reportDate(request.reportDate())
                .schemaVersion(request.schemaVersion())
                .generatedAt(toUtc(request.generatedAt()))
                .model(request.model())
                .language(request.language())
                .title(request.title())
                .summary(request.summary())
                .body(request.body())
                .highlights(objectMapper.writeValueAsString(request.safeHighlights()))
                .build());

        String result = existed
                ? DailyReportIngestResponse.UPDATED
                : DailyReportIngestResponse.CREATED;
        log.info("일일 리포트 수신: reportId={} reportDate={} highlights={}건 {}",
                request.reportId(), request.reportDate(), request.safeHighlights().size(), result);

        return new DailyReportIngestResponse(request.reportId(), request.reportDate(), result);
    }

    /**
     * 하루치 상세.
     *
     * <p><b>없으면 404 다.</b> 빈 응답을 주면 프론트가 빈 마크다운을 렌더링해
     * "리포트가 없는 날" 과 "본문이 비어 온 날" 이 화면에서 같아진다 —
     * 앞은 정상(주말·파이프라인 미가동)이고 뒤는 장애다.
     */
    @Transactional(readOnly = true)
    public DailyReportResponse getByDate(LocalDate date) {
        DailyReport report = dailyReportMapper.findByDate(date)
                .orElseThrow(() -> new BusinessException(ErrorCode.REPORT_NOT_FOUND,
                        date + " 리포트가 없습니다."));

        return new DailyReportResponse(
                report.getReportId(), report.getReportDate(), report.getTitle(),
                report.getSummary(), report.getBody(), parseHighlights(report),
                report.getModel(), report.getLanguage(),
                report.getGeneratedAt(), report.getReceivedAt());
    }

    /** 목록·캘린더용. <b>{@code body} 는 담지 않는다</b> — 64KB × 기간이면 응답이 통째로 커진다. */
    @Transactional(readOnly = true)
    public List<DailyReportSummaryResponse> list(LocalDate from, LocalDate to, Integer limit) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "from 은 to 보다 뒤일 수 없습니다.");
        }

        return dailyReportMapper.findSummaries(from, to, clampLimit(limit)).stream()
                .map(report -> new DailyReportSummaryResponse(
                        report.getReportId(), report.getReportDate(), report.getTitle(),
                        report.getSummary(), parseHighlights(report), report.getGeneratedAt()))
                .toList();
    }

    /**
     * 저장해 둔 JSON 문자열을 응답 모양으로 되돌린다.
     *
     * <p><b>깨져 있어도 리포트 전체를 버리지 않는다.</b> 하이라이트는 카드 몇 개고 본문이
     * 리포트의 본체라, 여기서 예외를 던지면 <b>카드 하나 때문에 리포트를 못 읽게 된다.</b>
     * 실제로 깨질 경로는 사람이 DB 를 손댔을 때뿐이지만, 그때도 본문은 보여야 한다.
     */
    private List<Map<String, Object>> parseHighlights(DailyReport report) {
        String json = report.getHighlights();
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, HIGHLIGHTS);
        } catch (RuntimeException e) {
            log.warn("리포트 highlights 파싱 실패 - 본문은 그대로 준다. reportDate={}",
                    report.getReportDate(), e);
            return List.of();
        }
    }

    private static int clampLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static java.time.LocalDateTime toUtc(OffsetDateTime value) {
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
