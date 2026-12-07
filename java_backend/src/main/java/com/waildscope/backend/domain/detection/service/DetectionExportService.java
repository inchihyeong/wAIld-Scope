package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionExportRow;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.time.format.DateTimeFormatter;

/**
 * 감지 CSV 내보내기. 정본은 docs/API_SPEC.md 5.10.
 *
 * <p><b>응답 봉투를 씌우지 않는 유일한 경로다.</b> 파일 본문을 그대로 내려준다.
 */
@Service
@RequiredArgsConstructor
public class DetectionExportService {

    /** 초과하면 기간을 좁히도록 400 을 준다. 5만 행이면 CSV 가 이미 7MB 대다. */
    private static final long MAX_ROWS = 50_000;

    /**
     * ★ UTF-8 BOM. 없으면 엑셀이 파일을 시스템 인코딩으로 열어 <b>한글이 전부 깨진다.</b>
     * 메모장·구글시트는 없어도 되지만 연구자가 여는 건 대개 엑셀이다.
     */
    private static final String BOM = "﻿";

    private static final String HEADER = "id,detectedAt,robotName,species,nameKo,scientificName,"
            + "confidence,verificationStatus,lat,lng,individualLabel";

    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final DetectionMapper detectionMapper;
    private final TeamService teamService;

    /** {@code detections_20231001_20231007.csv} */
    public String fileName(StatsPeriod period) {
        return "detections_" + period.from().format(FILE_DATE)
                + "_" + period.to().format(FILE_DATE) + ".csv";
    }

    /**
     * CSV 를 {@code writer} 에 흘려 쓴다.
     *
     * <p><b>행을 모아 두지 않는다.</b> 5만 행을 리스트로 올리면 수십 MB 가 힙에 뜨고
     * 동시 요청이 겹치면 그대로 위험하다. 매퍼가 한 행씩 넘겨주는 대로 바로 쓴다.
     *
     * <p>{@code @Transactional} 이 필요한 이유: 스트리밍 결과셋은 커넥션을 붙잡은 채
     * 읽어 나가야 한다. 트랜잭션 밖이면 첫 행을 읽기도 전에 커넥션이 반납될 수 있다.
     */
    @Transactional(readOnly = true)
    public void writeCsv(StatsPeriod period, Long userId, Writer writer) {
        teamService.requireMember(period.teamId(), userId);

        long total = detectionMapper.countForExport(period);
        if (total > MAX_ROWS) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "내보낼 행이 너무 많습니다 (" + total + "건, 최대 " + MAX_ROWS + "건). 기간을 좁혀 주세요.");
        }

        write(writer, BOM + HEADER + "\r\n");
        detectionMapper.streamForExport(period,
                context -> write(writer, toLine(context.getResultObject())));
    }

    private static String toLine(DetectionExportRow row) {
        return String.join(",",
                CsvFormat.field(row.id()),
                CsvFormat.field(row.detectedAt()),
                CsvFormat.field(row.robotName()),
                CsvFormat.field(row.species()),
                CsvFormat.field(row.nameKo()),
                CsvFormat.field(row.scientificName()),
                CsvFormat.field(row.confidence()),
                CsvFormat.field(row.verificationStatus()),
                CsvFormat.field(row.lat()),
                CsvFormat.field(row.lng()),
                CsvFormat.field(row.individualLabel())) + "\r\n";
    }

    /**
     * {@link ResultHandler} 는 검사 예외를 못 던진다. 여기서 감싸 올리면
     * 전역 핸들러가 500 으로 처리한다 — 다운로드 도중 끊긴 것이라 되돌릴 방법은 없다.
     */
    private static void write(Writer writer, String text) {
        try {
            writer.write(text);
        } catch (IOException e) {
            throw new UncheckedIOException("CSV 내보내기 중 응답 쓰기 실패", e);
        }
    }
}
