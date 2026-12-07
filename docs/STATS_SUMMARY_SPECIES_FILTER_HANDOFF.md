# `/stats/summary` 종 필터 파라미터 누락

> **대상**: `java_backend/` 담당자
> **작성 배경**: 통계 화면(`Stats.tsx`)의 종 필터 드롭다운을 걸어도 상단 KPI 카드①("총 감지
> 건수" 숫자·증감률·스파크라인)만 전체 종 합계를 계속 보여줍니다. 시간대별 차트·검수 현황·
> 신뢰도 구간 등 나머지는 필터가 다 먹히는데 이 카드만 안 먹혀서 사용자가 "필터가 고장났다"고
> 느낄 수 있는 상태입니다. 원인은 프론트가 아니라 컨트롤러 하나에 파라미터가 빠진 것으로
> 확인했습니다. 프론트 쪽 대응(`species` 전달)은 이미 끝냈고, 백엔드만 남았습니다.

---

## 1. 원인

[DetectionStatsController.java:37-47](../java_backend/src/main/java/com/waildscope/backend/domain/detection/controller/DetectionStatsController.java) — `/stats/summary`만 `species` 요청 파라미터를 안 받고 `StatsPeriod.of(...)` 호출에 `null`을 하드코딩합니다.

```java
@GetMapping("/summary")
public ApiResponse<StatsSummaryResponse> summary(
        @AuthenticationPrincipal Long userId,
        @RequestParam Long teamId,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
        @RequestParam(required = false) String tz) {

    StatsPeriod period = StatsPeriod.of(teamId, from, to, tz, null);   // ← 항상 null
    return ApiResponse.success(detectionStatsService.summary(period, userId));
}
```

바로 아래 `/hourly`(55-67행)는 같은 컨트롤러 안에서 이미 정확한 패턴으로 받고 있습니다 —
`summary`만 이 파라미터를 빠뜨린 것으로 보입니다.

## 2. SQL·서비스 계층은 이미 종 필터를 지원합니다

`StatsPeriod.species`가 `DetectionStatsMapper.xml`의 공용 `statsWhere`를 그대로 타므로,
`aggregate`(카드 숫자)와 `dailyCounts`(스파크라인 `trend`) 양쪽 다 `species`가 넘어오기만
하면 바로 필터링됩니다.

```xml
<sql id="statsWhere">
    WHERE d.team_id = #{p.teamId}
      AND d.detected_at &gt;= #{p.from}
      AND d.detected_at &lt;  #{p.to}
      AND d.verification_status &lt;&gt; 'FALSE_POSITIVE'
    <if test="p.species != null">
        AND COALESCE(d.species_corrected, d.species) = #{p.species}
    </if>
</sql>
```

즉 **SQL·매퍼·서비스는 손댈 필요가 없고, 컨트롤러 파라미터 하나만 뚫으면 됩니다.**

## 3. 수정

```java
@GetMapping("/summary")
public ApiResponse<StatsSummaryResponse> summary(
        @AuthenticationPrincipal Long userId,
        @RequestParam Long teamId,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
        @RequestParam(required = false) String tz,
        @RequestParam(required = false) String species) {

    StatsPeriod period = StatsPeriod.of(teamId, from, to, tz, species);
    return ApiResponse.success(detectionStatsService.summary(period, userId));
}
```

`API_SPEC.md` 5.5 문서에 `species` 쿼리 파라미터가 없다면 같이 추가해 주세요(5.6 `/hourly`
항목과 동일한 설명으로 맞추면 됩니다).

## 4. 프론트 쪽 이미 반영된 부분 (참고용, 손댈 필요 없음)

- [api/stats.ts](../react_frontend/src/api/stats.ts) — `getStatsSummary`가 `species`를 쿼리에
  실어 보내도록 `StatsSummaryQuery` 추가.
- [pages/Stats.tsx](../react_frontend/src/pages/Stats.tsx) — `getStatsSummary(teamId, { from, to, tz, species })` 호출로 종 필터 상태를 같이 전달.

위 컨트롤러 수정 전까지는 프론트가 파라미터를 보내도 서버가 무시하므로 필터가 안 먹힌 채로
남아 있습니다(부작용은 없음 — 그냥 무시될 뿐).

## 5. 테스트

매퍼 XML·SQL 변경이 없어 `integrationTest`는 필수는 아니지만, 컨트롤러 파라미터 바인딩과
`StatsPeriod.of` 호출 인자가 바뀌었으니 기존 `DetectionStatsControllerTest`(또는 동급 단위
테스트)에 "species 파라미터가 있으면 `StatsPeriod`에 그대로 실린다"는 케이스를 하나 추가하는
걸 권장합니다.

## 6. 체크리스트

- [ ] `DetectionStatsController.summary()`에 `species` 파라미터 추가 (3장 코드 그대로)
- [ ] `API_SPEC.md` 5.5에 `species` 쿼리 파라미터 문서화
- [ ] 컨트롤러 단위 테스트에 species 전달 케이스 추가
