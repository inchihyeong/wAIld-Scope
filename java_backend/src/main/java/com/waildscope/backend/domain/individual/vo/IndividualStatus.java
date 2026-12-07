package com.waildscope.backend.domain.individual.vo;

/**
 * 개체 상태. 정본은 docs/API_SPEC.md 6.1.
 *
 * <p><b>{@code MERGED} 는 사람이 지정할 수 없다.</b> 병합 API(6.5)만 이 값을 만든다.
 * 목록·집계에서는 항상 제외되며, 행을 지우지 않고 이 상태로 남기는 이유는
 * <b>re-ID 는 반드시 틀리기 때문</b>이다 — "cat_1 과 cat_3 을 같다고 봤다" 는 판단 이력이
 * 남아야 나중에 되짚을 수 있다 (schema.sql 6번).
 */
public enum IndividualStatus {

    /** 연구자가 확인한 개체. */
    CONFIRMED,

    /** 기본값. 만들어졌지만 아직 확인되지 않은 개체. */
    UNCONFIRMED,

    /** 다른 개체로 병합됨. {@code merged_into_id} 가 대상을 가리킨다. */
    MERGED;

    /**
     * 사람이 직접 지정할 수 있는 값인가.
     *
     * <p>{@code MERGED} 를 수정 API 로 열면 {@code merged_into_id} 가 비어 있는 채로
     * 상태만 MERGED 인 행이 생긴다 — 목록에서는 사라졌는데 어디로 합쳐졌는지는 모르는,
     * 되돌릴 수도 추적할 수도 없는 상태다.
     */
    public boolean isAssignableByUser() {
        return this != MERGED;
    }
}
