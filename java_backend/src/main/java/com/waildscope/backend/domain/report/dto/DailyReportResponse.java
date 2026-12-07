package com.waildscope.backend.domain.report.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 일일 리포트 상세 ({@code GET /reports/daily/{date}}). <b>{@code body} 가 들어 있는 유일한 응답</b>이다.
 *
 * <p>{@code body} 는 정형 마크다운이고 섹션 6개가 <b>순서·헤더 문구까지 고정</b>이다
 * (계약 3장). 프론트는 통째로 렌더링해도 되고 섹션 단위로 잘라 써도 된다 —
 * 해당 없는 섹션도 "특이사항 없음" 한 줄로 채워 오지 <b>생략되지 않는다.</b>
 *
 * @param highlights 카드 UI 용. ★ <b>{@code type} 어휘가 계속 늘어난다.</b>
 *                   프론트도 모르는 {@code type} 을 기본 카드로 렌더링해야 한다 —
 *                   서버는 검증하지 않고 받은 그대로 넘긴다
 * @param model      리포트를 쓴 LLM (예 {@code gpt-5.2}). 하단 출처 표기용.
 *                   ⚠️ <b>본문의 수치는 LLM 이 만든 것이 아니다</b> — 코드가 Gold 에서 뽑아
 *                   템플릿에 채운 값이라 신뢰해도 된다
 */
public record DailyReportResponse(
        String reportId,
        LocalDate reportDate,
        String title,
        String summary,
        String body,
        List<Map<String, Object>> highlights,
        String model,
        String language,
        LocalDateTime generatedAt,
        LocalDateTime receivedAt
) {
}
