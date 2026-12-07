package com.waildscope.backend.domain.detection.controller;

import com.waildscope.backend.domain.detection.dto.CorrectionsResponse;
import com.waildscope.backend.domain.detection.service.CorrectionQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Core AI → 사람 검수 결과 pull. 정본은 docs/other/Java-내부-API-구현-요청-계약.md 2장.
 *
 * <p>Airflow 가 dbt build 직전에 매시 당겨가 Silver 에 append 한다. {@code CORRECTED} 는
 * 사람 종으로 새 분석 행이 되고, {@code FALSE_POSITIVE} 는 negative sample 로 보존된다.
 *
 * <p><b>인증은 공용 내부 API Key</b>({@code InternalApiKeyFilter}) — 탐지 REST 백필과 같은 키다.
 * <b>응답 봉투는 씌우지 않는다.</b>
 */
@RestController
@RequestMapping("/internal/v1/corrections")
@RequiredArgsConstructor
public class InternalCorrectionController {

    private final CorrectionQueryService correctionQueryService;

    /**
     * 검수 결과 목록.
     *
     * @param since 이전 응답의 {@code nextSince} 를 그대로 되돌려준다. 최초 호출엔 없다.
     *              <b>inclusive</b> 라 경계 건이 중복돼도 되고, 저쪽이 멱등 처리한다.
     *              <p>오프셋이 붙은 ISO-8601 로 받는다 — 우리가 {@code Z} 로 내보내므로 그대로
     *              돌아오지만, {@code +09:00} 으로 와도 <b>UTC 로 정규화</b>해서 처리한다.
     *              오프셋이 없으면 파싱 단계에서 400 이다. 그게 맞다 —
     *              오프셋 없는 시각은 어느 시간대인지 알 수 없어 <b>9시간 어긋난 커서</b>가 된다.
     * @param limit 기본 500, 최대 2000.
     */
    @GetMapping
    public CorrectionsResponse getCorrections(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime since,
            @RequestParam(required = false) Integer limit) {

        return correctionQueryService.getCorrections(toUtc(since), limit);
    }

    /**
     * DB 의 {@code DATETIME} 은 타임존을 저장하지 않고 전부 UTC 로 통일돼 있다
     * ({@code TODO.md} A-8). 여기서 맞춰 두지 않으면 KST 커서가 UTC 로 둔갑해
     * <b>9시간치 정정이 통째로 누락된다.</b>
     */
    private static LocalDateTime toUtc(OffsetDateTime value) {
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
