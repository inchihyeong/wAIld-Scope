package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 정렬 파라미터는 {@code ORDER BY} 에 문자열로 꽂힌다.
 * 여기서 못 거르면 <b>SQL 인젝션</b>이라, 이 테스트가 유일한 방어선을 지킨다.
 */
class DetectionSearchConditionTest {

    private DetectionSearchCondition of(String sort) {
        return DetectionSearchCondition.of(1L, null, null, null, null, List.of(),
                null, null, false, sort, 0, 20);
    }

    @Test
    @DisplayName("sort 가 없으면 최신순이다")
    void defaultsToLatest() {
        DetectionSearchCondition c = of(null);

        assertThat(c.sortColumn()).isEqualTo("detected_at");
        assertThat(c.sortDirection()).isEqualTo("DESC");
    }

    @Test
    @DisplayName("카멜케이스 필드를 DB 컬럼으로 바꾼다")
    void mapsCamelCaseToColumn() {
        assertThat(of("detectedAt,asc").sortColumn()).isEqualTo("detected_at");
        assertThat(of("detectedAt,asc").sortDirection()).isEqualTo("ASC");
        assertThat(of("confidence,desc").sortColumn()).isEqualTo("confidence");
    }

    /** ★ 이게 뚫리면 임의 SQL 이 ORDER BY 에 들어간다. */
    @Test
    @DisplayName("허용 목록 밖 컬럼은 거부한다 — SQL 인젝션 차단")
    void rejectsUnknownColumn() {
        assertThatThrownBy(() -> of("id; DROP TABLE detections--,desc"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

        assertThatThrownBy(() -> of("password,desc"))
                .isInstanceOf(BusinessException.class);
    }

    /** 방향은 화이트리스트가 아니라 "asc 아니면 전부 DESC" 라 인젝션 여지가 없다. */
    @Test
    @DisplayName("이상한 방향은 DESC 로 떨어진다")
    void unknownDirectionFallsBackToDesc() {
        assertThat(of("detectedAt,'; DROP TABLE x--").sortDirection()).isEqualTo("DESC");
    }

    @Test
    @DisplayName("page/size 를 offset/limit 으로 바꾼다")
    void convertsPagingToOffset() {
        DetectionSearchCondition c = DetectionSearchCondition.of(1L, null, null, null, null,
                List.of(), null, null, false, null, 3, 20);

        assertThat(c.offset()).isEqualTo(60);
        assertThat(c.limit()).isEqualTo(20);
    }
}
