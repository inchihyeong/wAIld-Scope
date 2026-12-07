package com.waildscope.backend.domain.detection.service;

/**
 * CSV 필드 이스케이프. 정본은 docs/API_SPEC.md 5.10.
 *
 * <h2>수식 주입(CSV injection)을 막는다 ★</h2>
 * 엑셀·구글시트는 셀이 {@code =} {@code +} {@code -} {@code @} 로 시작하면 <b>수식으로 해석</b>한다.
 * 로봇 이름이나 종 국명은 사람이 입력하는 값이라, 누가 이름을 {@code =HYPERLINK(...)} 로 지어 두면
 * <b>CSV 를 연 연구자의 엑셀에서 그게 실행된다.</b> 파일을 받은 쪽에서 터지므로 서버 로그에는 안 남는다.
 * → 그런 값 앞에 작은따옴표를 붙여 문자열로 고정한다.
 *
 * <h2>RFC 4180</h2>
 * 쉼표·큰따옴표·개행이 들어간 값은 큰따옴표로 감싸고, 안의 큰따옴표는 두 번 쓴다.
 * 안 하면 종 이름에 쉼표 하나만 들어가도 열이 통째로 밀린다.
 */
final class CsvFormat {

    /** 엑셀이 수식 시작으로 보는 문자들. 탭·캐리지리턴도 앞에 붙으면 같은 취급을 받는다. */
    private static final String FORMULA_STARTERS = "=+-@\t\r";

    private CsvFormat() {
    }

    /** {@code null} 은 빈 칸으로 둔다. "null" 이라는 글자가 찍히면 연구자가 값으로 읽는다. */
    static String field(Object value) {
        if (value == null) {
            return "";
        }
        return escape(value.toString());
    }

    private static String escape(String raw) {
        String value = raw;

        if (!value.isEmpty() && FORMULA_STARTERS.indexOf(value.charAt(0)) >= 0) {
            value = "'" + value;
        }

        if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }
}
