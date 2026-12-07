package com.waildscope.backend.domain.report.service;

import com.waildscope.backend.domain.report.dto.DailyReportIngestRequest;
import com.waildscope.backend.domain.report.dto.DailyReportIngestResponse;
import com.waildscope.backend.domain.report.dto.DailyReportResponse;
import com.waildscope.backend.domain.report.mapper.DailyReportMapper;
import com.waildscope.backend.domain.report.vo.DailyReport;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들 —
 * <b>모르는 highlight type 을 거절하지 않는가</b>(거절하면 그날 리포트가 영영 유실된다),
 * 재전송이 덮어쓰는가, {@code CREATED}/{@code UPDATED} 판정 근거, 없는 날의 404.
 */
@ExtendWith(MockitoExtension.class)
class DailyReportServiceTest {

    private static final LocalDate DATE = LocalDate.parse("2026-08-03");

    @Mock DailyReportMapper dailyReportMapper;

    /** ObjectMapper 는 목이 아니다 — highlights JSON 왕복이 이 테스트의 검증 대상이다. */
    private final ObjectMapper objectMapper = new ObjectMapper();

    private DailyReportService service() {
        return new DailyReportService(dailyReportMapper, objectMapper);
    }

    private static DailyReportIngestRequest request(List<Map<String, Object>> highlights) {
        return new DailyReportIngestRequest(
                "report-2026-08-03", DATE, 1,
                OffsetDateTime.parse("2026-08-04T09:30:00+09:00"),
                "gpt-5.2", "ko",
                "야생동물 관측 일일 리포트 — 2026-08-03 (일)",
                "총 17회 관측(전일 +6).",
                "# 야생동물 관측 일일 리포트\n\n## 오늘의 핵심\n- 관측 17회",
                highlights);
    }

    private DailyReport captureSaved() {
        ArgumentCaptor<DailyReport> saved = ArgumentCaptor.forClass(DailyReport.class);
        verify(dailyReportMapper).upsert(saved.capture());
        return saved.getValue();
    }

    @Nested
    @DisplayName("수신")
    class Ingest {

        /**
         * ★★ 이 테스트가 이 파일에서 가장 중요하다.
         *
         * <p>계약 3장이 "{@code type} 어휘는 추후 확장 가능하므로 Java 는 모르는 {@code type} 을
         * 거절하지 말 것" 이라고 못 박았다. enum 으로 받으면 새 type 이 나오는 순간 400 이 되고,
         * <b>Airflow 는 4xx 를 재시도하지 않으므로 그날 리포트가 영영 유실된다.</b>
         */
        @Test
        @DisplayName("★ 처음 보는 highlight type 도 그대로 저장한다")
        void acceptsUnknownHighlightType() {
            given(dailyReportMapper.existsByDate(DATE)).willReturn(false);

            service().ingest(request(List.of(
                    Map.of("type", "SPECIES_SPIKE", "text", "고라니 3배 증가"),
                    // 계약 어휘에 없는 값 + 계약에 없는 필드까지 섞었다
                    Map.of("type", "AURORA_SIGHTED", "text", "새 어휘", "severity", "HIGH"))));

            String stored = captureSaved().getHighlights();
            assertThat(stored).contains("AURORA_SIGHTED").contains("severity");
        }

        @Test
        @DisplayName("highlights 를 안 보낸 날도 받는다 (특이사항 없음)")
        void acceptsMissingHighlights() {
            given(dailyReportMapper.existsByDate(DATE)).willReturn(false);

            assertThatCode(() -> service().ingest(request(null))).doesNotThrowAnyException();
            assertThat(captureSaved().getHighlights()).isEqualTo("[]");
        }

        /**
         * ★ upsert 의 affected rows 로 가르면 안 된다 — Connector/J 가 "매칭된 행 수" 를
         * 돌려줘서 <b>내용이 같은 재전송에도 1</b> 이 나온다. 존재 확인이 upsert 앞에 있어야 한다.
         */
        @Test
        @DisplayName("★ 재전송은 UPDATED 다 (덮어쓰기 - 409 가 아니다)")
        void resendOverwrites() {
            given(dailyReportMapper.existsByDate(DATE)).willReturn(true);

            DailyReportIngestResponse response = service().ingest(request(List.of()));

            assertThat(response.result()).isEqualTo(DailyReportIngestResponse.UPDATED);
            verify(dailyReportMapper).upsert(any());
        }

        @Test
        @DisplayName("처음 받은 날짜는 CREATED 다")
        void firstReceiveIsCreated() {
            given(dailyReportMapper.existsByDate(DATE)).willReturn(false);

            assertThat(service().ingest(request(List.of())).result())
                    .isEqualTo(DailyReportIngestResponse.CREATED);
        }

        /** 오프셋이 붙어 오므로 UTC 로 정규화한다. 안 하면 KST 값이 UTC 컬럼에 그대로 들어간다. */
        @Test
        @DisplayName("generatedAt 을 UTC 로 정규화한다")
        void normalizesGeneratedAtToUtc() {
            given(dailyReportMapper.existsByDate(DATE)).willReturn(false);

            service().ingest(request(List.of()));

            assertThat(captureSaved().getGeneratedAt())
                    .isEqualTo(LocalDateTime.parse("2026-08-04T00:30:00"));
        }

        /** reportDate 는 KST 집계일이다 — 변환하면 하루가 밀린다. */
        @Test
        @DisplayName("reportDate 는 변환하지 않는다")
        void keepsReportDateAsIs() {
            given(dailyReportMapper.existsByDate(DATE)).willReturn(false);

            service().ingest(request(List.of()));

            assertThat(captureSaved().getReportDate()).isEqualTo(DATE);
        }

        @Test
        @DisplayName("모르는 schemaVersion 은 400 이고 저장하지 않는다")
        void rejectsUnknownSchemaVersion() {
            DailyReportIngestRequest bad = new DailyReportIngestRequest(
                    "report-2026-08-03", DATE, 2, null, null, null, "t", null, "b", List.of());

            assertThatThrownBy(() -> service().ingest(bad))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(dailyReportMapper, never()).upsert(any());
        }
    }

    @Nested
    @DisplayName("조회")
    class Query {

        private DailyReport stored(String highlights) {
            return DailyReport.builder()
                    .reportId("report-2026-08-03")
                    .reportDate(DATE)
                    .title("제목")
                    .summary("요약")
                    .body("# 본문")
                    .highlights(highlights)
                    .model("gpt-5.2")
                    .build();
        }

        @Test
        @DisplayName("없는 날짜는 404 REPORT_NOT_FOUND 다 (빈 응답이 아니다)")
        void missingDateIs404() {
            given(dailyReportMapper.findByDate(DATE)).willReturn(Optional.empty());

            assertThatThrownBy(() -> service().getByDate(DATE))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.REPORT_NOT_FOUND);
        }

        @Test
        @DisplayName("저장된 highlights JSON 이 배열로 되돌아온다")
        void parsesHighlights() {
            given(dailyReportMapper.findByDate(DATE)).willReturn(Optional.of(
                    stored("[{\"type\":\"ROBOT_FAULT\",\"text\":\"배터리 저전압 1회\"}]")));

            DailyReportResponse response = service().getByDate(DATE);

            assertThat(response.highlights()).hasSize(1);
            assertThat(response.highlights().get(0))
                    .containsEntry("type", "ROBOT_FAULT")
                    .containsEntry("text", "배터리 저전압 1회");
        }

        /**
         * 하이라이트는 카드 몇 개고 본문이 리포트의 본체다.
         * 파싱 실패로 예외를 던지면 <b>카드 하나 때문에 리포트를 통째로 못 읽게 된다.</b>
         */
        @Test
        @DisplayName("★ highlights 가 깨져 있어도 본문은 준다")
        void brokenHighlightsDoNotHideBody() {
            given(dailyReportMapper.findByDate(DATE)).willReturn(Optional.of(stored("{깨진 JSON")));

            DailyReportResponse response = service().getByDate(DATE);

            assertThat(response.body()).isEqualTo("# 본문");
            assertThat(response.highlights()).isEmpty();
        }

        @Test
        @DisplayName("limit 은 기본 30 · 최대 366 이다")
        void clampsLimit() {
            given(dailyReportMapper.findSummaries(any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                    .willReturn(List.of());

            service().list(null, null, null);
            service().list(null, null, 5000);
            service().list(null, null, -1);

            ArgumentCaptor<Integer> limit = ArgumentCaptor.forClass(Integer.class);
            verify(dailyReportMapper, org.mockito.Mockito.times(3))
                    .findSummaries(any(), any(), limit.capture());
            assertThat(limit.getAllValues()).containsExactly(30, 366, 30);
        }

        @Test
        @DisplayName("from 이 to 보다 뒤면 400 이다")
        void rejectsReversedRange() {
            assertThatThrownBy(() -> service().list(DATE.plusDays(1), DATE, null))
                    .isInstanceOf(BusinessException.class);
        }
    }
}
