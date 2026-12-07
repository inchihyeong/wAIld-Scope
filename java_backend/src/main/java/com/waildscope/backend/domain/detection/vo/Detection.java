package com.waildscope.backend.domain.detection.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * detections 테이블에 대응하는 POJO. INSERT 파라미터로 쓴다.
 *
 * <p><b>AI 원본과 사람의 정정을 나눠 담는다.</b>
 * {@code species}/{@code confidence} 는 Core AI 만 쓰고, 사람이 종을 고치면
 * {@code species_corrected} 에 따로 들어간다. 이 클래스에는 정정 컬럼이 없다 —
 * 수신 경로가 정정을 건드릴 일이 없어야 하기 때문이다.
 * 한 컬럼에 덮어썼다면 AI 재분석이 사람의 판단을 지워버린다 (CORE_AI_SYNC.md 5.2).
 *
 * <p>{@code teamId} 는 {@code robots} 를 거치면 알 수 있는데도 비정규화해 저장한다.
 * 통계 API 가 전부 팀 기준이라, 없으면 집계할 때마다 detections 전체를 조인해야 한다.
 *
 * <p>고도·GPS오차·방위각 컬럼은 테이블에 있지만 이 VO 에 없다. 센서가 없어 항상 NULL 이다.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Detection {

    private Long id;
    /** Core AI 의 eventId. UNIQUE 라 재전송이 중복 INSERT 되지 않는다. */
    private String sourceEventId;

    /**
     * Core AI 의 encounterId (방문 1회). 같은 방문에서 쪼개진 트랙들이 같은 값을 갖는다.
     * 관측 횟수는 이걸로 센다 — 행 수는 트랙 수라 실제보다 2배 넘게 부풀려진다.
     */
    private String encounterId;

    private Long teamId;
    private Long robotId;

    /**
     * 개체. Core AI 의 {@code animalId} 를 {@code animal_individuals} 로 해석한 결과다.
     * 사람이 손으로 붙인 값도 같은 컬럼에 들어간다 — 그래서 재전송이 이 값을 덮지 않게
     * upsert 에서 {@code COALESCE} 로 막는다 (DetectionMapper.xml).
     */
    private Long individualId;

    private String species;
    private BigDecimal confidence;
    private BigDecimal detectionConfidence;
    private String analysisStatus;
    private String identityStatus;

    private BigDecimal lat;
    private BigDecimal lng;

    private BigDecimal temperature;
    private BigDecimal humidity;

    /**
     * 크롭된 대표 이미지 1장의 <b>S3 객체 키</b>. 완전한 URL 이 아니다 —
     * 버킷이 퍼블릭 차단이라 조회 시점에 권한을 확인하고 presigned URL 로 서명해 내보낸다.
     * (컬럼명은 {@code image_url} 이지만 담기는 값은 키다)
     */
    private String imageKey;
    private Integer imageWidth;
    private Integer imageHeight;

    /** 트랙 시작 시각. UTC 로 정규화된 값만 들어온다. */
    private LocalDateTime detectedAt;
    private Integer durationMs;
    private LocalDateTime ingestedAt;
}
