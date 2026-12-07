package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 경계값을 잘못 받으면 지도가 <b>엉뚱한 영역을 보여주거나 조용히 0건</b>이 된다.
 * 예외가 안 나는 종류라 여기서 못 박는다.
 */
class MapSearchConditionTest {

    private static final Long TEAM_ID = 4L;

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static MapSearchCondition of(String minLat, String maxLat, String minLng, String maxLng) {
        return MapSearchCondition.of(TEAM_ID, d(minLat), d(maxLat), d(minLng), d(maxLng),
                null, null, null, null);
    }

    @Test
    @DisplayName("limit 을 안 주면 500 이다")
    void defaultLimit() {
        MapSearchCondition c = of("37.0", "38.0", "127.0", "129.0");

        assertThat(c.limit()).isEqualTo(500);
    }

    /** COUNT 쿼리 없이 잘림을 판정하려고 한 건 더 떠 온다. */
    @Test
    @DisplayName("실제 조회는 limit 보다 한 건 더 떠 온다")
    void fetchesOneExtra() {
        MapSearchCondition c = MapSearchCondition.of(TEAM_ID,
                d("37.0"), d("38.0"), d("127.0"), d("129.0"), null, null, null, 500);

        assertThat(c.fetchLimit()).isEqualTo(501);
    }

    @Test
    @DisplayName("limit 상한은 2000 이다")
    void clampsLimit() {
        MapSearchCondition c = MapSearchCondition.of(TEAM_ID,
                d("37.0"), d("38.0"), d("127.0"), d("129.0"), null, null, null, 999999);

        assertThat(c.limit()).isEqualTo(2000);
        assertThat(c.fetchLimit()).isEqualTo(2001);
    }

    @Test
    @DisplayName("경계가 하나라도 없으면 400 이다")
    void rejectsMissingBounds() {
        assertThatThrownBy(() -> MapSearchCondition.of(TEAM_ID,
                null, d("38.0"), d("127.0"), d("129.0"), null, null, null, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);
    }

    /** 뒤집힌 경계를 그냥 통과시키면 BETWEEN 이 0건을 주고, 사용자는 "데이터가 없다" 고 읽는다. */
    @Test
    @DisplayName("min 이 max 보다 크거나 같으면 400 이다")
    void rejectsInvertedBounds() {
        assertThatThrownBy(() -> of("38.0", "37.0", "127.0", "129.0"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> of("37.0", "37.0", "127.0", "129.0"))
                .isInstanceOf(BusinessException.class);
        // 날짜변경선을 걸치면 경도가 두 구간으로 쪼개져 단순 BETWEEN 으로 안 잡힌다.
        assertThatThrownBy(() -> of("37.0", "38.0", "179.0", "-179.0"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("좌표 범위를 벗어나면 400 이다")
    void rejectsOutOfRange() {
        assertThatThrownBy(() -> of("-91.0", "38.0", "127.0", "129.0"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> of("37.0", "38.0", "127.0", "181.0"))
                .isInstanceOf(BusinessException.class);
    }
}
