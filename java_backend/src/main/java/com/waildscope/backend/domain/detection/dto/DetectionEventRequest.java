package com.waildscope.backend.domain.detection.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Core AI 가 보내는 탐지 관측 1건. 정본은 docs/CORE_AI_SYNC.md 4.2 필드표.
 *
 * <p><b>1건 = 트랙 1개 = 동물 관측 1회</b>다. 프레임마다 오지 않는다.
 * 엣지가 트래킹해 트랙이 끝날 때 한 번 보내고, 종 분류·중복제거·대표이미지 선정은 Core AI 가 한다.
 * 이 전제가 깨지면 모든 통계가 "프레임 수"로 부풀려지는데, <b>백엔드는 그걸 감지할 수 없다</b>
 * — 예외가 나는 게 아니라 숫자가 조용히 틀려진다 (CORE_AI_SYNC.md 2.1).
 *
 * <p><b>오탐(동물 아님)은 젯슨이 거른다.</b> 젯슨의 동물 유무 이진 판정이 곧 필터이고,
 * Core AI 는 그 뒤에서 종만 정한다. 여기 도착한 건 <b>이미 "동물" 로 판정된 관측</b>이다.
 * 남는 건 젯슨 자신의 오검출뿐이라 사람 검수({@code FALSE_POSITIVE})로 처리한다.
 *
 * <p>그래서 사람이 고치는 것도 둘로 갈린다 — <b>종이 틀린 것({@code CORRECTED})</b>과
 * <b>애초에 동물이 아닌 것({@code FALSE_POSITIVE})</b>. 합치면 오분류 건의 관측 사실
 * 자체가 사라진다. 통계는 후자만 뺀다 (CORE_AI_SYNC.md 2.1).
 *
 * <p><b>시각은 오프셋이 필수다.</b> {@link OffsetDateTime} 으로 받으므로
 * {@code "2026-06-15T07:49:56"} 처럼 오프셋 없는 값은 역직렬화 단계에서 걸러진다.
 * {@code Z} 든 {@code +09:00} 이든 상관없다 — 어느 쪽이든 UTC 로 정규화해 저장한다.
 * 오프셋을 강제하지 않으면 KST 를 UTC 로 착각해 9시간이 통째로 어긋난다.
 *
 * <p><b>위치는 lat/lng 둘뿐이다.</b> 고도·GPS오차·방위각은 로봇에 센서가 없어 받지 않는다.
 * {@code bbox} 도 받지 않는다 — 올라오는 이미지가 원본 프레임이 아니라 crop 이라
 * 이미지 자체가 이미 동물 부분이고, 상류 bbox 는 원본 프레임 기준이라 좌표계가 다르다.
 */
public record DetectionEventRequest(

        @NotBlank @Size(max = 64)
        String eventId,

        @NotBlank @Size(max = 128)
        String deviceId,

        /**
         * <b>한 번의 방문</b> — 한 마리가 한 카메라에 나타난 한 번.
         * 같은 방문에서 쪼개진 트랙들은 이 값이 <b>같다</b>.
         *
         * <p>★ 관측 횟수를 세는 근거다. 엣지 트래커가 한 마리를 여러 트랙으로 쪼개므로
         * 행 수({@code COUNT(*)})는 관측 수가 아니라 <b>트랙 수</b>다 — 실측 2.24배.
         * 집계는 {@code COUNT(DISTINCT encounter_id)} 로 센다 (계약 5장).
         *
         * <p><b>optional 이다.</b> Core AI 배포 전이거나 분석이 안 돈 건은 안 온다.
         * 없으면 그 트랙이 곧 방문 1회로 취급된다(집계의 COALESCE 폴백).
         */
        @Size(max = 36)
        String encounterId,

        /**
         * <b>개체</b> — 다른 날에도 본 그놈. 같은 개체가 내일 다시 오면
         * {@code encounterId} 는 달라지고 이 값은 <b>같다</b>.
         *
         * <p><b>거의 안 오는 게 지금은 정상이다.</b> Core AI 는 검증된 re-ID 임계값으로
         * 판정된 건({@code identityStatus} 가 {@code MATCHED}/{@code NEW})만 내보내는데,
         * 종별 분리도 검증이 끝난 종이 아직 없다. 삵·반달가슴곰·담비·오소리처럼
         * 개체마다 생김새가 다른 종부터 흘러들어온다.
         *
         * <p><b>{@code identityStatus} 로 거르지 않는다.</b> 저쪽이 이미 걸러서 보낸다 —
         * 여기서 또 거르면 조건이 두 곳에 생겨 한쪽만 바뀔 때 조용히 어긋난다 (계약 4장).
         *
         * <p><b>전송 시점의 canonical ID 다.</b> 사람 검수로 개체가 병합됐으면 Core AI 가
         * merge map 을 반영해 보내므로 받은 값을 그대로 쓰면 된다.
         */
        @Size(max = 64)
        String animalId,

        @NotBlank @Size(max = 100)
        String species,

        @NotNull @DecimalMin("0.0") @DecimalMax("1.0")
        BigDecimal confidence,

        @Size(max = 20)
        String analysisStatus,

        @Size(max = 20)
        String identityStatus,

        /** 젯슨의 "동물일 확률". 종 신뢰도(confidence)와 다른 값이다. 낮으면 오탐 후보. */
        @DecimalMin("0.0") @DecimalMax("1.0")
        BigDecimal detectionConfidence,

        @NotNull @DecimalMin("-90.0") @DecimalMax("90.0")
        BigDecimal lat,

        @NotNull @DecimalMin("-180.0") @DecimalMax("180.0")
        BigDecimal lng,

        /** 섭씨. 센서 고장 시 null 이 온다 — 0 으로 채우면 영하 0도와 구분되지 않는다. */
        BigDecimal temperature,

        /** %RH. 위와 같다. */
        BigDecimal humidity,

        /**
         * 크롭된 대표 이미지 1장의 <b>S3 객체 키</b>.
         * 예: {@code observations/device_id=JIRI-CAM-01/date=2026-06-15/<eventId>/01.jpg}
         *
         * <p><b>완전한 URL 이 아니라 키를 받는다.</b> 버킷이 퍼블릭 차단이라 URL 을 받아봐야
         * 브라우저가 못 열고, 팀 권한을 확인한 뒤 조회 시점에 서명해야 하기 때문이다.
         * 상류(엣지 명세 2장·3.1)가 원래 {@code s3_key} 를 갖고 있어 변환 부담도 없다.
         *
         * <p><b>축소본(thumbnail)은 받지 않는다</b> — 이미 동물 부분만 잘라낸 crop 이라
         * 목록 썸네일로 그대로 쓸 수 있다 (CORE_AI_SYNC.md 4.3).
         */
        @NotBlank @Size(max = 500)
        String imageKey,

        Integer imageWidth,

        Integer imageHeight,

        /** 트랙 시작 시각(상류 first_seen_at). FE 의 detectedAt 이 이 값이다. */
        @NotNull
        OffsetDateTime detectedAt,

        /** 관측 지속 시간. "1.8초간 관측" 표시에 쓴다. */
        Integer durationMs,

        OffsetDateTime analyzedAt,

        /**
         * 중앙 수집 서버의 수신 시각. 라즈베리파이에는 RTC 가 없어 detectedAt 을 신뢰할 수 없는데,
         * 수집 서버는 NTP 동기화된 시계를 가지므로 두 값을 비교하면 로봇 시계 이상을 잡아낼 수 있다.
         */
        OffsetDateTime ingestedAt
) {
}
