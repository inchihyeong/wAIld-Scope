package com.waildscope.backend.domain.species.vo;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 정정은 자유 입력이라 <b>여기가 유일한 방어선</b>이다.
 * 못 거르면 {@code "Water Deer"} · {@code "water-deer"} · {@code "water_deer "} 가
 * 서로 다른 종으로 등록되어 도넛 조각이 셋으로 갈라진다.
 */
class SpeciesCodeTest {

    @Test
    @DisplayName("같은 종의 여러 표기가 한 코드로 모인다")
    void normalizesToSingleCode() {
        assertThat(SpeciesCode.normalize("water_deer")).isEqualTo("water_deer");
        assertThat(SpeciesCode.normalize("  water_deer  ")).isEqualTo("water_deer");
        assertThat(SpeciesCode.normalize("Water Deer")).isEqualTo("water_deer");
        assertThat(SpeciesCode.normalize("water-deer")).isEqualTo("water_deer");
        assertThat(SpeciesCode.normalize("WATER   DEER")).isEqualTo("water_deer");
    }

    @Test
    @DisplayName("숫자와 밑줄은 그대로 둔다")
    void keepsDigitsAndUnderscore() {
        assertThat(SpeciesCode.normalize("species_2")).isEqualTo("species_2");
    }

    /** 이 값은 표시명이 아니라 차트 색상·마스터 조인의 키다. 국명은 label_ko 가 갖는다. */
    @Test
    @DisplayName("한글은 거부한다")
    void rejectsKorean() {
        assertThatThrownBy(() -> SpeciesCode.normalize("고라니"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);
    }

    @Test
    @DisplayName("빈 값은 거부한다")
    void rejectsBlank() {
        assertThatThrownBy(() -> SpeciesCode.normalize(null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SpeciesCode.normalize("   "))
                .isInstanceOf(BusinessException.class);
    }

    /** 조용히 지우면 연구자가 자기가 적은 것과 다른 종이 등록된 걸 모른다. */
    @Test
    @DisplayName("허용 밖 문자는 지우지 않고 400 을 던진다")
    void rejectsIllegalCharactersInsteadOfStripping() {
        assertThatThrownBy(() -> SpeciesCode.normalize("water_deer!"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);
        assertThatThrownBy(() -> SpeciesCode.normalize("water.deer"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> SpeciesCode.normalize("'; DROP TABLE species--"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("컬럼 폭(100자)을 넘으면 거부한다")
    void rejectsTooLong() {
        assertThat(SpeciesCode.normalize("a".repeat(100))).hasSize(100);

        assertThatThrownBy(() -> SpeciesCode.normalize("a".repeat(101)))
                .isInstanceOf(BusinessException.class);
    }
}
