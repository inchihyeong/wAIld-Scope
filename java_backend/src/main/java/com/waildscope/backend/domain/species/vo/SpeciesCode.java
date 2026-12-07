package com.waildscope.backend.domain.species.vo;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 종 코드 정규화. 정본은 docs/API_SPEC.md 5.4.1.
 *
 * <p><b>검수 정정은 자유 입력이다.</b> 마스터에 있는 종만 고르게 막지 않는다 —
 * AI팀이 전체 클래스 목록을 못 주는 이상(BioCLIP 이 open-vocabulary),
 * 막으면 연구자가 실제로 본 동물을 적을 수 없다.
 *
 * <p>대신 <b>값의 모양만 강제한다.</b> 자유 입력을 그대로 받으면
 * {@code "Water Deer"} · {@code "water-deer"} · {@code "water_deer "} 가 전부
 * <b>서로 다른 종</b>이 되어 도넛 조각이 셋으로 갈라진다.
 *
 * <p>한글은 거부한다. 이 값은 표시명이 아니라 <b>차트 색상과 마스터 조인의 키</b>이고,
 * 계약상 영문 스네이크다({@code CORE_AI_SYNC.md} 3.5). 국명은 {@code species.label_ko} 가 갖는다.
 */
public final class SpeciesCode {

    /** {@code detections.species_corrected} 컬럼 폭과 같다. */
    private static final int MAX_LENGTH = 100;

    private static final Pattern SEPARATORS = Pattern.compile("[\\s-]+");
    private static final Pattern ALLOWED = Pattern.compile("[a-z0-9_]+");

    private SpeciesCode() {
    }

    /**
     * {@code "  Water Deer "} → {@code "water_deer"}.
     *
     * @throws BusinessException 정규화 후에도 허용 문자 밖이면 400.
     *                           조용히 걸러내지 않는 이유는, 오타를 지운 채 저장하면
     *                           연구자가 자기가 적은 것과 다른 종이 등록된 걸 모르기 때문이다.
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "종을 입력해 주세요.");
        }

        // Locale.ROOT: 터키어 로케일에서 'I' 가 'ı' 로 내려가 허용 문자 검사에 걸린다.
        String normalized = SEPARATORS
                .matcher(raw.trim().toLowerCase(Locale.ROOT))
                .replaceAll("_");

        if (!ALLOWED.matcher(normalized).matches()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "종 코드는 영문 소문자·숫자·밑줄만 쓸 수 있습니다 (예: water_deer). 입력값: " + raw);
        }
        if (normalized.length() > MAX_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "종 코드는 " + MAX_LENGTH + "자를 넘을 수 없습니다.");
        }
        return normalized;
    }
}
