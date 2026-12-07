package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionExportRow;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.apache.ibatis.session.ResultContext;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DetectionExportServiceTest {

    private static final Long TEAM_ID = 4L;
    private static final Long USER_ID = 11L;

    @Mock DetectionMapper detectionMapper;
    @Mock TeamService teamService;
    @InjectMocks DetectionExportService service;

    private static StatsPeriod period() {
        return StatsPeriod.of(TEAM_ID,
                LocalDateTime.parse("2026-10-01T00:00:00"),
                LocalDateTime.parse("2026-10-08T00:00:00"),
                null, null);
    }

    private static DetectionExportRow row(String robotName, String nameKo) {
        return new DetectionExportRow(4821L, "2026-10-07 14:42:10", robotName,
                "water_deer", nameKo, "Hydropotes inermis",
                new BigDecimal("0.9234"), "UNVERIFIED",
                new BigDecimal("37.8213456"), new BigDecimal("128.5041234"), null);
    }

    /** 매퍼가 한 행씩 넘겨주는 동작을 흉내낸다. */
    private void givenRows(List<DetectionExportRow> rows) {
        willAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            ResultHandler<DetectionExportRow> handler = invocation.getArgument(1);
            for (DetectionExportRow row : rows) {
                handler.handleResult(new StubContext(row));
            }
            return null;
        }).given(detectionMapper).streamForExport(any(), any());
    }

    private String writeCsv() {
        StringWriter writer = new StringWriter();
        service.writeCsv(period(), USER_ID, writer);
        return writer.toString();
    }

    @Test
    @DisplayName("BOM 과 헤더로 시작한다 - 없으면 엑셀에서 한글이 깨진다")
    void startsWithBomAndHeader() {
        given(detectionMapper.countForExport(any())).willReturn(1L);
        givenRows(List.of(row("1번 산악로봇", "고라니")));

        String csv = writeCsv();

        assertThat(csv).startsWith("﻿id,detectedAt,robotName,species,nameKo,scientificName,"
                + "confidence,verificationStatus,lat,lng,individualLabel\r\n");
    }

    @Test
    @DisplayName("행이 지역 시각·정정값으로 찍힌다")
    void writesRows() {
        given(detectionMapper.countForExport(any())).willReturn(1L);
        givenRows(List.of(row("1번 산악로봇", "고라니")));

        String csv = writeCsv();

        assertThat(csv).contains("4821,2026-10-07 14:42:10,1번 산악로봇,water_deer,고라니,"
                + "Hydropotes inermis,0.9234,UNVERIFIED,37.8213456,128.5041234,\r\n");
    }

    /** 이름이 =HYPERLINK 면 연구자 엑셀에서 실행된다. 서버 로그엔 안 남는다. */
    @Test
    @DisplayName("로봇 이름의 수식이 무력화된다")
    void neutralisesFormulaInRobotName() {
        given(detectionMapper.countForExport(any())).willReturn(1L);
        givenRows(List.of(row("=HYPERLINK(\"http://evil\")", "고라니")));

        assertThat(writeCsv()).contains("\"'=HYPERLINK");
    }

    @Test
    @DisplayName("5만 행을 넘으면 400 이고 스트리밍을 시작하지 않는다")
    void rejectsOverLimit() {
        given(detectionMapper.countForExport(any())).willReturn(50_001L);

        assertThatThrownBy(() -> writeCsv())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

        verify(detectionMapper, never()).streamForExport(any(), any());
    }

    @Test
    @DisplayName("정확히 5만 행은 통과한다")
    void allowsExactlyMaxRows() {
        given(detectionMapper.countForExport(any())).willReturn(50_000L);
        givenRows(List.of());

        assertThat(writeCsv()).contains("id,detectedAt");
    }

    @Test
    @DisplayName("팀원이 아니면 세지도 않는다")
    void blocksNonMember() {
        willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM, "소속 팀이 아닙니다."))
                .given(teamService).requireMember(TEAM_ID, USER_ID);

        assertThatThrownBy(() -> writeCsv())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

        verify(detectionMapper, never()).countForExport(any());
    }

    @Test
    @DisplayName("파일명에 기간이 들어간다")
    void fileNameCarriesPeriod() {
        assertThat(service.fileName(period())).isEqualTo("detections_20261001_20261008.csv");
    }

    /** MyBatis 가 넘겨주는 컨텍스트 중 실제로 쓰는 건 getResultObject() 뿐이다. */
    private record StubContext(DetectionExportRow row) implements ResultContext<DetectionExportRow> {
        @Override public DetectionExportRow getResultObject() { return row; }
        @Override public int getResultCount() { return 1; }
        @Override public boolean isStopped() { return false; }
        @Override public void stop() { }
    }
}
