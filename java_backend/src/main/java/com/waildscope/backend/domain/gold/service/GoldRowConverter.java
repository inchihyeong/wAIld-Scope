package com.waildscope.backend.domain.gold.service;

import com.waildscope.backend.domain.gold.vo.GoldModel;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * JSON 값을 DB 컬럼 타입으로 바꾼다. <b>Gold 수신에서 조용히 틀어질 수 있는 곳이 여기다.</b>
 *
 * <p>변환을 한 클래스에 모은 이유: 시각과 불리언이 <b>틀려도 예외가 안 나는</b> 종류라서다.
 * 아홉 모델에 흩어 두면 한 군데만 어긋나도 못 찾는다.
 *
 * <p>결과는 {@link GoldModel#columns()} <b>순서 그대로의 값 리스트</b>다.
 * INSERT 가 같은 순서로 컬럼을 나열하므로 순서가 곧 계약이다.
 */
final class GoldRowConverter {

    private GoldRowConverter() {
    }

    /**
     * 행 하나를 컬럼 순서대로 값 리스트로 바꾼다.
     *
     * <p>없는 키는 {@code null} 로 둔다 — 컬럼 검증을 이미 통과했으므로 키 누락은
     * "값이 null" 과 같은 뜻이다. 여기서 다시 막으면 nullable 컬럼이 전부 걸린다.
     */
    static List<Object> toValues(GoldModel model, Map<String, Object> row, int rowIndex) {
        List<Object> values = new ArrayList<>(model.columns().size());
        for (GoldModel.Column column : model.columns()) {
            values.add(convert(model, column, row.get(column.name()), rowIndex));
        }
        return values;
    }

    private static Object convert(GoldModel model, GoldModel.Column column, Object raw, int rowIndex) {
        if (raw == null) {
            return null;
        }
        try {
            return switch (column.type()) {
                case STRING -> raw.toString();
                // ★ observed_date 는 KST 발생일이다. 변환하면 하루가 밀린다 (명세서 2절).
                case DATE -> LocalDate.parse(raw.toString());
                case TIMESTAMP -> toUtc(raw.toString());
                case LONG -> asLong(raw);
                case DOUBLE -> asDouble(raw);
                case BOOL01 -> asBool01(raw);
            };
        // DateTimeParseException·NumberFormatException 은 둘 다 IllegalArgumentException 하위다.
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "Gold 값을 해석할 수 없습니다: model=" + model.payloadKey()
                            + " row=" + rowIndex + " column=" + column.name()
                            + " type=" + column.type() + " value=" + raw);
        }
    }

    /**
     * 오프셋이 붙은 시각을 UTC 로 정규화한다.
     *
     * <p>계약 명세서 2절이 {@code +00:00} 을 명시하도록 정해 뒀다(백엔드가 요청한 조정이다).
     * <b>오프셋이 없으면 거부한다</b> — UTC 인지 KST 인지 알 수 없는 값을 그대로 저장하면
     * 9시간 밀린 데이터가 쌓이고, 나중에 봐도 맞는지 틀린지 구분이 안 된다.
     * 감지 수신({@code detectedAt})과 같은 규칙이다.
     */
    private static java.time.LocalDateTime toUtc(String value) {
        return OffsetDateTime.parse(value)
                .withOffsetSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
    }

    private static Long asLong(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        return Long.valueOf(raw.toString());
    }

    private static Double asDouble(Object raw) {
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            // ClickHouse 의 NaN·무한대는 상류가 null 로 바꿔 보내기로 돼 있지만(계약 3.1),
            // 새어 나오면 MySQL DOUBLE 에 못 들어가 INSERT 가 통째로 실패한다. 여기서 막는다.
            return (Double.isNaN(value) || Double.isInfinite(value)) ? null : value;
        }
        double value = Double.parseDouble(raw.toString());
        return (Double.isNaN(value) || Double.isInfinite(value)) ? null : value;
    }

    /**
     * 0/1 정수를 그대로 받는다.
     *
     * <p>⚠️ 계약이 <b>{@code true}/{@code false} 가 아니라 정수 0/1</b> 이라고 못 박았다
     * (명세서 2절). 그래도 불리언이 오면 받아 준다 — 저쪽 직렬화가 바뀌었을 때
     * 스냅샷 전체를 거부하는 것보다 낫다. 0/1 외의 숫자는 계약 위반이라 막는다.
     */
    private static Integer asBool01(Object raw) {
        if (raw instanceof Boolean bool) {
            return bool ? 1 : 0;
        }
        long value = asLong(raw);
        if (value != 0 && value != 1) {
            throw new IllegalArgumentException("0 또는 1 이어야 한다: " + raw);
        }
        return (int) value;
    }
}
