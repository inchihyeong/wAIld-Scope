package com.waildscope.backend.domain.report.mapper;

import com.waildscope.backend.domain.report.vo.DailyReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 일일 리포트 저장을 <b>실제 MySQL 로</b> 확인한다.
 *
 * <p>단위 테스트로는 대신할 수 없는 것들:
 * <ul>
 *   <li><b>{@code ON DUPLICATE KEY UPDATE} 가 {@code report_date} 로 걸리는가</b> —
 *       {@code report_id} 로 걸리면 리포트 재생성 시 같은 날 두 행이 생긴다</li>
 *   <li><b>{@code MEDIUMTEXT} 가 64KB 한글 본문을 안 자르는가</b> — {@code TEXT} 였으면
 *       에러가 아니라 <b>표가 깨진 리포트</b>로 나온다</li>
 *   <li><b>JSON 컬럼 왕복</b> — 저장한 문자열이 그대로 돌아오는가</li>
 *   <li><b>목록에 {@code body} 가 안 실리는가</b></li>
 * </ul>
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}).
 */
@SpringBootTest
@Transactional
class DailyReportMapperIT {

    private static final LocalDate DATE = LocalDate.parse("2026-08-03");

    @Autowired DailyReportMapper mapper;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    /**
     * 개발 DB 에 그날 리포트가 이미 있으면 {@code existsByDate} 검증이 뒤집힌다.
     *
     * <p>실제로 밟았다 — 손으로 한 번 POST 해 본 행이 남아 있어 {@code clean} 후 첫 실행에서
     * 터졌다. <b>테스트가 개발 DB 상태에 기대면 안 된다.</b> 롤백되므로 실제 데이터는 안 지워진다.
     */
    @org.junit.jupiter.api.BeforeEach
    void clearTestDates() {
        jdbc.update("DELETE FROM daily_reports WHERE report_date BETWEEN ? AND ?",
                DATE, DATE.plusDays(2));
    }

    private static DailyReport report(String reportId, LocalDate date, String title, String body) {
        return DailyReport.builder()
                .reportId(reportId)
                .reportDate(date)
                .schemaVersion(1)
                .generatedAt(LocalDateTime.parse("2026-08-04T00:30:00"))
                .model("gpt-5.2")
                .language("ko")
                .title(title)
                .summary("총 17회 관측(전일 +6).")
                .body(body)
                .highlights("[{\"type\":\"SPECIES_SPIKE\",\"text\":\"고라니 3배 증가\"}]")
                .build();
    }

    /**
     * ★ 같은 날짜에 <b>다른 {@code reportId}</b> 로 다시 오면 덮어써야 한다.
     *
     * <p>계약이 "리포트를 다시 생성하면 최신본이 유효하다" 고 정했다. 유니크를
     * {@code report_id} 에 걸었다면 여기서 <b>같은 날짜에 두 행</b>이 생겨
     * {@code findByDate} 가 어느 것을 줄지 알 수 없게 된다.
     */
    @Test
    @DisplayName("★ 같은 날짜 재전송은 reportId 가 달라도 덮어쓴다")
    void upsertKeyIsReportDate() {
        mapper.upsert(report("report-2026-08-03", DATE, "첫 번째", "# 본문 1"));
        mapper.upsert(report("report-2026-08-03-rev2", DATE, "재생성본", "# 본문 2"));

        assertThat(mapper.findSummaries(DATE, DATE, 10)).hasSize(1);
        assertThat(mapper.findByDate(DATE)).get().satisfies(saved -> {
            assertThat(saved.getTitle()).isEqualTo("재생성본");
            assertThat(saved.getBody()).isEqualTo("# 본문 2");
            assertThat(saved.getReportId()).isEqualTo("report-2026-08-03-rev2");
        });
    }

    /**
     * ★ 계약이 본문 상한을 <b>64KB</b> 로 잡았는데 utf8mb4 는 한글 한 자가 3바이트다.
     * {@code TEXT}(65,535 <b>바이트</b>)면 한글 2만 자를 조금 넘겨 잘리고,
     * 잘린 마크다운은 에러가 아니라 <b>표가 깨진 리포트</b>로 화면에 나온다.
     */
    @Test
    @DisplayName("★ 64KB 한글 본문이 잘리지 않는다 (MEDIUMTEXT)")
    void keepsLargeKoreanBody() {
        // 3만 자 = utf8mb4 로 약 90KB. TEXT 였으면 여기서 잘린다.
        String body = "관측".repeat(15_000);

        mapper.upsert(report("report-2026-08-03", DATE, "긴 리포트", body));

        assertThat(mapper.findByDate(DATE)).get()
                .extracting(DailyReport::getBody)
                .satisfies(saved -> assertThat((String) saved).hasSize(30_000));
    }

    @Test
    @DisplayName("JSON 컬럼에 넣은 highlights 가 그대로 돌아온다")
    void roundTripsHighlightsJson() {
        mapper.upsert(report("report-2026-08-03", DATE, "제목", "# 본문"));

        assertThat(mapper.findByDate(DATE)).get()
                .extracting(DailyReport::getHighlights)
                .satisfies(json -> assertThat((String) json)
                        .contains("SPECIES_SPIKE").contains("고라니 3배 증가"));
    }

    /** 목록에 본문이 실리면 30일치가 곧 2MB 응답이 된다. */
    @Test
    @DisplayName("★ 목록에는 body 가 실리지 않는다")
    void listOmitsBody() {
        mapper.upsert(report("report-2026-08-03", DATE, "제목", "# 아주 긴 본문"));

        List<DailyReport> summaries = mapper.findSummaries(DATE, DATE, 10);

        assertThat(summaries).singleElement().satisfies(row -> {
            assertThat(row.getTitle()).isEqualTo("제목");
            assertThat(row.getHighlights()).isNotNull();
            assertThat(row.getBody()).isNull();
        });
    }

    @Test
    @DisplayName("목록은 최근 날짜부터 주고 기간은 양끝을 포함한다")
    void listIsRecentFirstAndInclusive() {
        mapper.upsert(report("r-1", DATE, "8/3", "b"));
        mapper.upsert(report("r-2", DATE.plusDays(1), "8/4", "b"));
        mapper.upsert(report("r-3", DATE.plusDays(2), "8/5", "b"));

        assertThat(mapper.findSummaries(DATE, DATE.plusDays(2), 10))
                .extracting(DailyReport::getTitle)
                .containsExactly("8/5", "8/4", "8/3");

        assertThat(mapper.findSummaries(DATE.plusDays(1), DATE.plusDays(1), 10))
                .extracting(DailyReport::getTitle)
                .containsExactly("8/4");
    }

    @Test
    @DisplayName("limit 이 걸린다")
    void listRespectsLimit() {
        mapper.upsert(report("r-1", DATE, "8/3", "b"));
        mapper.upsert(report("r-2", DATE.plusDays(1), "8/4", "b"));

        assertThat(mapper.findSummaries(null, null, 1)).hasSize(1);
    }

    @Test
    @DisplayName("existsByDate 가 신규/갱신을 가른다")
    void existsByDate() {
        assertThat(mapper.existsByDate(DATE)).isFalse();

        mapper.upsert(report("report-2026-08-03", DATE, "제목", "# 본문"));

        assertThat(mapper.existsByDate(DATE)).isTrue();
    }
}
