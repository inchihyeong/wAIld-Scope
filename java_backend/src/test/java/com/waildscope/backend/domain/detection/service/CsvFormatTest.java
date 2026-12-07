package com.waildscope.backend.domain.detection.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <b>CSV 수식 주입이 이 클래스의 존재 이유다.</b> 로봇 이름·종 국명은 사람이 입력하는 값이라
 * {@code =HYPERLINK(...)} 같은 걸 넣어 두면 <b>CSV 를 연 연구자의 엑셀에서 실행된다.</b>
 * 파일을 받은 쪽에서 터지므로 서버 로그에는 아무것도 안 남는다.
 */
class CsvFormatTest {

    @Test
    @DisplayName("수식으로 시작하는 값 앞에 작은따옴표를 붙인다")
    void neutralisesFormulas() {
        assertThat(CsvFormat.field("=HYPERLINK(\"http://evil\",\"click\")"))
                .startsWith("\"'=HYPERLINK");
        assertThat(CsvFormat.field("+1234")).isEqualTo("'+1234");
        assertThat(CsvFormat.field("-1+1")).isEqualTo("'-1+1");
        assertThat(CsvFormat.field("@SUM(A1)")).isEqualTo("'@SUM(A1)");
    }

    /** 종 이름에 쉼표 하나만 들어가도 열이 통째로 밀린다. */
    @Test
    @DisplayName("쉼표·큰따옴표·개행이 있으면 감싸고 큰따옴표는 두 번 쓴다")
    void quotesPerRfc4180() {
        assertThat(CsvFormat.field("고라니, 수컷")).isEqualTo("\"고라니, 수컷\"");
        assertThat(CsvFormat.field("이름 \"별칭\"")).isEqualTo("\"이름 \"\"별칭\"\"\"");
        assertThat(CsvFormat.field("1번\n로봇")).isEqualTo("\"1번\n로봇\"");
    }

    @Test
    @DisplayName("평범한 값은 그대로 둔다")
    void leavesPlainValuesAlone() {
        assertThat(CsvFormat.field("water_deer")).isEqualTo("water_deer");
        assertThat(CsvFormat.field("2026-07-30 14:42:10")).isEqualTo("2026-07-30 14:42:10");
        assertThat(CsvFormat.field(4821L)).isEqualTo("4821");
    }

    /** "null" 이라는 글자가 찍히면 연구자가 값으로 읽는다. */
    @Test
    @DisplayName("null 은 빈 칸이다")
    void nullBecomesEmpty() {
        assertThat(CsvFormat.field(null)).isEmpty();
    }
}
