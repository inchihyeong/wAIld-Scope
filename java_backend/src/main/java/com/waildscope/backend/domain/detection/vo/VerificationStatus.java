package com.waildscope.backend.domain.detection.vo;

/**
 * 사람의 검수 결과. 정본은 docs/API_SPEC.md 0.10.
 *
 * <p><b>{@link #CORRECTED} 와 {@link #FALSE_POSITIVE} 는 다른 사건이다.</b>
 * 종을 틀린 것을 오탐으로 처리하면 <b>관측 사실 자체가 사라진다</b> —
 * 동물은 실제로 있었고 이름만 틀린 것이다. 그래서 통계도 다르게 다룬다:
 * {@code CORRECTED} 는 정정된 종으로 집계하고, {@code FALSE_POSITIVE} 만 제외한다.
 */
public enum VerificationStatus {

    /** 아직 사람이 안 봄. DB 기본값. 통계 포함 */
    UNVERIFIED,

    /** 사람이 확인 — AI 판정이 맞다. 통계 포함 */
    VERIFIED,

    /** 사람이 종을 고침. <b>정정된 종으로</b> 집계 */
    CORRECTED,

    /** 애초에 동물이 아니었다(젯슨 오검출). 통계 제외 */
    FALSE_POSITIVE;

    /** 종 정정값을 남기는 상태는 이것뿐이다. 나머지는 정정을 지운다. */
    public boolean keepsCorrectedSpecies() {
        return this == CORRECTED;
    }

    /**
     * 되돌리기({@code UNVERIFIED})는 검수 기록 자체를 지운다.
     * "누가 언제 봤다" 를 남긴 채 미검수로 되돌리면 검수율이 실제와 어긋난다.
     */
    public boolean clearsReviewer() {
        return this == UNVERIFIED;
    }
}
