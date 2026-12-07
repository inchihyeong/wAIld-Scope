package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 감지 목록 조회 조건. 정본은 docs/API_SPEC.md 5.2.
 *
 * <p><b>정렬 컬럼·방향을 화이트리스트로 강제한다.</b> 이 값들은 {@code ORDER BY} 에
 * 문자열로 꽂히는데(MyBatis {@code ${}}), 쿼리 파라미터를 그대로 흘리면
 * <b>SQL 인젝션이 된다.</b> 바인딩 파라미터로는 컬럼명을 넘길 수 없으므로
 * 여기서 허용 목록에 없는 값을 잘라내는 것이 유일한 방어선이다.
 *
 * <p>기간은 <b>반열림 {@code [from, to)}</b> 이다. 일·주 경계가 겹치지 않는다.
 */
public record DetectionSearchCondition(
        Long teamId,
        LocalDateTime from,
        LocalDateTime to,
        String robotUid,
        String species,
        List<String> verificationStatuses,
        BigDecimal minConfidence,
        BigDecimal maxConfidence,
        boolean includeFalsePositive,
        String sortColumn,
        String sortDirection,
        int offset,
        int limit
) {

    /** ORDER BY 에 들어갈 수 있는 컬럼. 값은 실제 DB 컬럼명이다. */
    private static final Set<String> SORTABLE = Set.of("detected_at", "confidence");

    private static final String DEFAULT_SORT = "detected_at";

    /**
     * {@code sort=detectedAt,desc} 형태를 안전한 컬럼·방향으로 바꾼다.
     * 허용 목록 밖이면 400 이다 — 조용히 기본값으로 떨어뜨리면
     * 프론트가 오타를 낸 걸 모른 채 엉뚱한 순서를 정상으로 받아들인다.
     */
    public static DetectionSearchCondition of(Long teamId, LocalDateTime from, LocalDateTime to,
                                              String robotUid, String species,
                                              List<String> verificationStatuses,
                                              BigDecimal minConfidence, BigDecimal maxConfidence,
                                              boolean includeFalsePositive, String sort,
                                              int page, int size) {
        String column = DEFAULT_SORT;
        String direction = "DESC";

        if (sort != null && !sort.isBlank()) {
            String[] parts = sort.split(",", 2);
            column = toColumn(parts[0].trim());
            if (parts.length == 2) {
                direction = "asc".equalsIgnoreCase(parts[1].trim()) ? "ASC" : "DESC";
            }
        }

        return new DetectionSearchCondition(teamId, from, to, robotUid, species,
                verificationStatuses, minConfidence, maxConfidence, includeFalsePositive,
                column, direction, page * size, size);
    }

    private static String toColumn(String field) {
        String column = switch (field) {
            case "detectedAt" -> "detected_at";
            case "confidence" -> "confidence";
            default -> field;
        };
        if (!SORTABLE.contains(column)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "정렬할 수 없는 필드입니다: " + field);
        }
        return column;
    }
}
