package com.waildscope.backend.domain.individual.dto;

import com.waildscope.backend.domain.individual.vo.IndividualStatus;

import java.time.LocalDateTime;

/**
 * 개체 목록 조회 조건 (6.1).
 *
 * <p><b>{@code MERGED} 는 조건과 무관하게 항상 빠진다.</b> 매퍼 WHERE 에 고정으로 박아 두었다 —
 * 병합된 개체가 목록에 뜨면 같은 동물이 두 장의 카드로 보인다.
 *
 * @param from 기간 시작. {@code to} 와 함께 주면 <b>seenCount 를 기간 내로 다시 센다</b>
 * @param to   기간 끝
 */
public record IndividualSearchCondition(
        Long teamId,
        String species,
        String q,
        IndividualStatus status,
        LocalDateTime from,
        LocalDateTime to,
        int limit,
        int offset
) {

    /** 한 번에 내려주는 최대 건수. 개체는 카드 UI 라 감지 목록보다 작게 잡는다. */
    private static final int MAX_SIZE = 100;
    private static final int DEFAULT_SIZE = 24;

    public static IndividualSearchCondition of(Long teamId, String species, String q,
                                               IndividualStatus status,
                                               LocalDateTime from, LocalDateTime to,
                                               int page, int size) {
        int safeSize = clampSize(size);
        int safePage = Math.max(page, 0);
        return new IndividualSearchCondition(
                teamId,
                blankToNull(species),
                escapeLike(blankToNull(q)),
                status,
                from,
                to,
                safeSize,
                safePage * safeSize);
    }

    public static int clampSize(int size) {
        if (size <= 0) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }

    /** 기간이 둘 다 있어야 기간 집계로 간다. 하나만 오면 무시하고 누적값을 쓴다. */
    public boolean hasPeriod() {
        return from != null && to != null;
    }

    /**
     * LIKE 와일드카드를 문자로 되돌린다.
     *
     * <p>이걸 안 하면 검색어 {@code "%"} 하나가 <b>전체 일치</b>가 되고, {@code "_"} 는
     * 임의의 한 글자가 된다. 사용자는 오타를 냈다고 생각하는데 결과는 멀쩡히 나오니
     * 틀렸다는 것조차 모른다. 이스케이프 문자는 매퍼에서 {@code ESCAPE '!'} 로 선언한다.
     */
    private static String escapeLike(String value) {
        if (value == null) {
            return null;
        }
        return value.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
