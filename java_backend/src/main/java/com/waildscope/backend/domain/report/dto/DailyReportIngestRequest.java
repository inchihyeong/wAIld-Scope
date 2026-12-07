package com.waildscope.backend.domain.report.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * Core AI Airflow 가 매일 08:30 KST 에 보내는 일일 리포트 1건.
 * 정본은 docs/other/Java-내부-API-구현-요청-계약.md 3장.
 *
 * <p>★ <b>Gold 스냅샷과 달리 필드가 camelCase 다.</b> 같은 문서·같은 인증 키로 오는 경로인데
 * 이름 규칙이 다르다 — Gold 쪽에 {@code @JsonProperty("gold_run_id")} 가 붙어 있는 걸 보고
 * 여기도 snake_case 라고 짐작하면 <b>전 필드가 null 로 들어온다.</b> 계약 3장 예시가 정본이다.
 *
 * <p>★ <b>수치는 LLM 이 만들지 않는다.</b> 표·핵심 지표는 Core AI 코드가 Gold 쿼리 결과를
 * 템플릿에 채우고, LLM 은 요약 문장과 "특이사항 분석" 문단만 쓴다. 숫자 할루시네이션이
 * 구조적으로 불가능한 설계라 <b>본문 수치를 검산하지 않는다.</b>
 *
 * @param reportId      멱등 키. {@code report-{reportDate}} 형태다.
 *                      ⚠️ <b>우리 저장 키는 {@code reportDate} 다</b> — 이유는 스키마 주석 참고
 * @param reportDate    <b>KST 기준 집계일</b>. 시각이 아니라 날짜라 변환하지 않는다
 * @param generatedAt   오프셋이 붙어 온다({@code +00:00}). 저장은 UTC 로 정규화한다
 * @param body          정형 마크다운 6섹션. <b>최대 64KB</b>
 * @param highlights    카드 UI 용 {@code [{type, text}]}.
 *                      ★ <b>타입 있는 DTO 로 받지 않는다</b> — 아래 주석 참고
 */
public record DailyReportIngestRequest(

        @NotBlank @Size(max = 100)
        String reportId,

        @NotNull
        LocalDate reportDate,

        @NotNull
        Integer schemaVersion,

        OffsetDateTime generatedAt,

        @Size(max = 50)
        String model,

        @Size(max = 10)
        String language,

        @NotBlank @Size(max = 300)
        String title,

        @Size(max = 2000)
        String summary,

        @NotBlank
        String body,

        /*
         * ★ record 가 아니라 Map 으로 받는다.
         *
         *   계약 3장이 "type 어휘는 추후 확장 가능하므로 Java 는 모르는 type 을 거절하지 말 것"
         *   이라고 못 박았다. enum 으로 받으면 새 type 이 나오는 순간 리포트가 통째로 400 이 되고,
         *   Airflow 는 4xx 를 재시도하지 않으므로 그날 리포트가 영영 유실된다.
         *
         *   String 필드 두 개짜리 record 로도 어휘 문제는 풀리지만, 저쪽이 필드를 하나 더
         *   붙이면 Jackson 이 조용히 버린다. Map 이면 <b>보낸 것이 그대로 저장되고 그대로 나간다</b> —
         *   우리는 이 값을 해석하지 않고 프론트에 전달만 하므로 타입을 알 이유가 없다.
         *   Gold 수신부가 rows 를 Map 으로 받는 것과 같은 판단이다.
         */
        List<Map<String, Object>> highlights
) {

        /** {@code highlights} 를 아예 안 보내는 날이 있다 (특이사항 없음). null 과 빈 배열을 같게 본다. */
        public List<Map<String, Object>> safeHighlights() {
                return highlights == null ? List.of() : highlights;
        }
}
