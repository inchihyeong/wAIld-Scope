package com.waildscope.backend.domain.gold.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Gold 스냅샷 세대 하나. {@code gold_projection_runs} 에 대응한다.
 *
 * <p><b>이 행이 "어느 세대를 보여줄지" 를 정한다.</b> 아홉 projection 테이블의 행은
 * 전부 {@code goldRunId} 를 들고 있고, 조회는 {@code ACTIVE} 인 run 의 행만 본다.
 * 적재 도중 서버가 죽어도 그 run 은 {@code LOADING} 인 채로 남아 <b>기존 ACTIVE 가 그대로</b>다.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GoldProjectionRun {

    /** 상태값. 계약 5장이 정한 네 가지다. */
    public static final String LOADING = "LOADING";
    public static final String ACTIVE = "ACTIVE";
    public static final String SUPERSEDED = "SUPERSEDED";
    public static final String FAILED = "FAILED";

    private Long id;

    /** Airflow DAG run 식별자. 멱등 키다 — 같은 run 재시도는 같은 값으로 온다. */
    private String goldRunId;

    private Integer schemaVersion;

    /**
     * 재전송 판정용. <b>재계산해서 검증하지 않는다</b> (CORE_AI_SYNC.md 6.2-2) —
     * Jackson 과 Python 의 float 직렬화가 달라 정상 요청이 409 로 튕긴다.
     * 같은 {@code goldRunId} 로 <b>다른</b> 값이 오면 409 를 주는 데만 쓴다.
     */
    private String contentSha256;

    private String source;
    private LocalDateTime generatedAt;
    private String status;
    private Integer totalRows;
    private String failureReason;
    private LocalDateTime activatedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public boolean isActive() {
        return ACTIVE.equals(status);
    }
}
