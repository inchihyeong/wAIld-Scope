package com.waildscope.backend.domain.dashboard.dto;

/**
 * 홈 화면 지표. 정본은 docs/API_SPEC.md 5.11.
 *
 * <p><b>{@code /stats/summary} 와 합치지 않는다.</b> 여기는 <b>기간 개념이 없는 현재 상태</b>
 * (오늘 들어온 감지, 검수 대기)이고, {@code /stats/summary} 는 선택 기간 집계다.
 * 합치면 홈에도 기간 선택기가 필요해진다.
 *
 * <p>감지 관련 수치는 <b>오탐({@code FALSE_POSITIVE})을 뺀 값</b>이다 (0.6).
 * 종은 정정값 기준이다 — {@code COALESCE(species_corrected, species)} (0.7).
 *
 * <p><b>{@code onlineCount} 는 2026-07-31 에 뺐다.</b> {@code robots.status} 를 채울 경로가
 * 없었다 — MQTT {@code robot/{uid}/status} 구독에서 와야 하는데 백엔드가 구독하지 않아
 * 등록 직후 기본값에서 영영 바뀌지 않았다. 없는 데이터를 만들어내느니 필드를 없앴다.
 * 로봇이 살아 있는지는 {@code GET /robots/{uid}/devices} 의 {@code lastSeenAt} 으로 본다.
 *
 * @param totalRobotCount     삭제되지 않은 팀 로봇 전체
 * @param todayDetectionCount <b>오늘</b> 들어온 감지. "오늘" 은 요청 {@code tz}(기본 KST) 기준이다 —
 *                            UTC 로 끊으면 한국 시각 오전 9시에 날짜가 바뀐다
 * @param speciesCount        지금까지 이 팀이 관측한 종 수 (전체 기간)
 * @param individualCount     식별된 개체 수. 병합된 개체는 빼고 센다
 * @param unassignedCount     개체가 지정되지 않은 감지 수.
 *                            <b>개체 식별은 2차라 1차에서는 사실상 감지 전체와 같다</b>
 * @param unverifiedCount     검수 대기 건수. 사이드바 REVIEW 배지에 쓴다
 */
public record DashboardResponse(
        long totalRobotCount,
        long todayDetectionCount,
        long speciesCount,
        long individualCount,
        long unassignedCount,
        long unverifiedCount
) {
}
