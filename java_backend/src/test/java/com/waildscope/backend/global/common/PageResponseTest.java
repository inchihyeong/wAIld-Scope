package com.waildscope.backend.global.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 페이지 경계 계산. 프론트가 "다음 페이지" 버튼을 여기에 걸어서
 * off-by-one 이 나면 마지막 페이지가 안 보이거나 빈 페이지를 부른다.
 */
class PageResponseTest {

    private PageResponse<String> page(int page, int size, long total) {
        return PageResponse.of(List.of(), page, size, total);
    }

    @Test
    @DisplayName("총 건수가 페이지 크기로 나누어떨어지지 않으면 올림한다")
    void roundsUpTotalPages() {
        assertThat(page(0, 20, 143).totalPages()).isEqualTo(8);   // 7페이지 + 3건
        assertThat(page(0, 20, 140).totalPages()).isEqualTo(7);   // 딱 떨어짐
    }

    /** 마지막 페이지에서 hasNext 가 true 면 빈 페이지를 부르게 된다. */
    @Test
    @DisplayName("마지막 페이지면 hasNext 가 false 다")
    void lastPageHasNoNext() {
        assertThat(page(6, 20, 140).hasNext()).isFalse();   // 0~6 이 마지막
        assertThat(page(5, 20, 140).hasNext()).isTrue();
    }

    @Test
    @DisplayName("결과가 없으면 페이지도 0이고 다음도 없다")
    void emptyResult() {
        PageResponse<String> p = page(0, 20, 0);

        assertThat(p.totalPages()).isZero();
        assertThat(p.hasNext()).isFalse();
    }

    /** 딱 한 페이지 분량일 때 다음이 있다고 하면 안 된다. */
    @Test
    @DisplayName("정확히 한 페이지면 hasNext 가 false 다")
    void exactlyOnePage() {
        PageResponse<String> p = page(0, 20, 20);

        assertThat(p.totalPages()).isEqualTo(1);
        assertThat(p.hasNext()).isFalse();
    }
}
