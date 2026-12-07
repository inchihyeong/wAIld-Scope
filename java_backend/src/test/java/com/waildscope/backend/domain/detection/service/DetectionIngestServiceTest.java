package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionEventRequest;
import com.waildscope.backend.domain.detection.dto.DetectionIngestResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.detection.vo.Detection;
import com.waildscope.backend.domain.individual.mapper.IndividualMapper;
import com.waildscope.backend.domain.individual.service.IndividualService;
import com.waildscope.backend.domain.species.service.SpeciesService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들만 검증한다 —
 * 시각 오프셋 정규화(9시간 어긋남), 미등록 장치 거부, 배치 부분 성공.
 */
@ExtendWith(MockitoExtension.class)
class DetectionIngestServiceTest {

    private static final Long ROBOT_ID = 7L;
    private static final Long TEAM_ID = 4L;
    private static final String DEVICE = "JIRI-CAM-01";
    private static final OffsetDateTime AT = OffsetDateTime.parse("2026-06-14T22:49:56Z");

    @Mock DetectionMapper detectionMapper;
    @Mock IndividualMapper individualMapper;
    @Mock IndividualService individualService;
    @Mock SpeciesService speciesService;
    @InjectMocks DetectionIngestService service;

    private DetectionEventRequest event(String eventId, String device, OffsetDateTime detectedAt) {
        return event(eventId, device, detectedAt, null, null);
    }

    private DetectionEventRequest event(String eventId, String device, OffsetDateTime detectedAt,
                                        String encounterId, String animalId) {
        return new DetectionEventRequest(
                eventId, device, encounterId, animalId, "water_deer", new BigDecimal("0.9234"),
                "COMPLETED", "NEW", new BigDecimal("0.8030"),
                new BigDecimal("35.3368670"), new BigDecimal("127.7318100"),
                new BigDecimal("18.4"), new BigDecimal("81.2"),
                "https://s3/a.jpg", 1920, 1080,
                detectedAt, 1761, null, null);
    }

    private void givenRegisteredDevice() {
        given(detectionMapper.findRobotRefByDeviceId(DEVICE))
                .willReturn(Optional.of(new DetectionMapper.RobotRef(ROBOT_ID, TEAM_ID)));
    }

    @Nested
    @DisplayName("시각 정규화")
    class Timestamps {

        /**
         * KST(+09:00)로 들어온 값을 그대로 저장하면 9시간이 통째로 어긋난다.
         * 시간대 그래프가 야행성 패턴을 정반대로 그리게 되는 자리라 반드시 막아야 한다.
         */
        @Test
        @DisplayName("KST 로 와도 UTC 로 변환해 저장한다")
        void convertsKstToUtc() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));

            service.ingest(List.of(event("evt-1", DEVICE,
                    OffsetDateTime.parse("2026-06-15T07:49:56+09:00"))));

            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getDetectedAt())
                    .isEqualTo(LocalDateTime.parse("2026-06-14T22:49:56"));
        }

        @Test
        @DisplayName("Z 로 와도 같은 값으로 저장한다")
        void keepsUtcAsIs() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));

            service.ingest(List.of(event("evt-1", DEVICE,
                    OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getDetectedAt())
                    .isEqualTo(LocalDateTime.parse("2026-06-14T22:49:56"));
        }
    }

    @Nested
    @DisplayName("장치 매핑")
    class DeviceMapping {

        /** 미등록 장치는 소속 팀을 정할 근거가 없다. 저장하면 조회가 불가능한 고아 행이 된다. */
        @Test
        @DisplayName("등록되지 않은 deviceId 는 저장하지 않고 거부한다")
        void rejectsUnknownDevice() {
            given(detectionMapper.findRobotRefByDeviceId("JIRI-CAM-99")).willReturn(Optional.empty());

            DetectionIngestResponse response =
                    service.ingest(List.of(event("evt-1", "JIRI-CAM-99", OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            assertThat(response.accepted()).isZero();
            assertThat(response.rejected()).isEqualTo(1);
            assertThat(response.results().get(0).error().code()).isEqualTo("DEVICE_NOT_REGISTERED");
            verify(detectionMapper, never()).upsert(any());
        }

        /** 로봇의 소속 팀을 감지에 비정규화해 넣는다. 없으면 통계가 팀을 못 거른다. */
        @Test
        @DisplayName("장치가 속한 로봇·팀을 감지에 채운다")
        void fillsRobotAndTeam() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));

            service.ingest(List.of(event("evt-1", DEVICE, OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getRobotId()).isEqualTo(ROBOT_ID);
            assertThat(captor.getValue().getTeamId()).isEqualTo(TEAM_ID);
        }
    }

    /**
     * encounterId·animalId 수신 (Core AI 계약 4장).
     *
     * <p>encounterId 가 저장되지 않으면 <b>모든 집계가 조용히 트랙 수로 돌아간다</b> —
     * 예외도 로그도 없이 숫자만 2배 넘게 부풀려진다.
     */
    @Nested
    @DisplayName("encounterId · animalId")
    class CoreAiIdentifiers {

        @Test
        @DisplayName("encounterId 를 그대로 저장한다")
        void storesEncounterId() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));

            service.ingest(List.of(event("evt-1", DEVICE, AT, "enc-abc", null)));

            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getEncounterId()).isEqualTo("enc-abc");
        }

        /**
         * Core AI 배포 전이거나 분석이 안 돈 건은 두 값이 안 온다.
         * 그때 저장이 막히면 관측이 통째로 유실된다 — 옵셔널이어야 한다.
         */
        @Test
        @DisplayName("둘 다 없어도 저장한다 (개체는 미지정)")
        void savesWithoutBothIdentifiers() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));
            given(individualService.resolveFromCoreAi(TEAM_ID, "water_deer", null)).willReturn(null);

            DetectionIngestResponse response =
                    service.ingest(List.of(event("evt-1", DEVICE, AT, null, null)));

            assertThat(response.accepted()).isEqualTo(1);
            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getEncounterId()).isNull();
            assertThat(captor.getValue().getIndividualId()).isNull();
            verify(individualMapper, never()).refreshStats(any());
        }

        @Test
        @DisplayName("animalId 가 해석되면 개체를 붙이고 파생값을 다시 센다")
        void linksIndividualAndRefreshes() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));
            given(individualService.resolveFromCoreAi(TEAM_ID, "water_deer", "animal-7"))
                    .willReturn(55L);

            service.ingest(List.of(event("evt-1", DEVICE, AT, "enc-abc", "animal-7")));

            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getIndividualId()).isEqualTo(55L);
            // seenCount 를 안 다시 세면 새 감지가 개체 카드에 영영 반영되지 않는다.
            verify(individualMapper).refreshStats(55L);
        }

        /**
         * 개체 연결은 부가 정보고 관측 자체가 아니다. 여기서 터져 감지가 거부되면
         * SQS 로 되돌아가 재배달되는데, 다시 시도해도 같은 곳에서 또 터진다.
         */
        @Test
        @DisplayName("개체 해석이 실패해도 감지는 저장한다")
        void savesEvenIfIndividualResolutionReturnsNull() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));
            given(individualService.resolveFromCoreAi(TEAM_ID, "water_deer", "animal-7"))
                    .willReturn(null);

            DetectionIngestResponse response =
                    service.ingest(List.of(event("evt-1", DEVICE, AT, "enc-abc", "animal-7")));

            assertThat(response.accepted()).isEqualTo(1);
            ArgumentCaptor<Detection> captor = ArgumentCaptor.forClass(Detection.class);
            verify(detectionMapper).upsert(captor.capture());
            assertThat(captor.getValue().getIndividualId()).isNull();
        }
    }

    @Nested
    @DisplayName("배치")
    class Batch {

        /**
         * 미등록 장치 한 건 때문에 나머지 정상 관측이 통째로 유실되면 안 된다.
         * 이게 깨지면 탐지가 조용히 사라진다 — 이 시스템에서 가장 비싼 사고다.
         */
        @Test
        @DisplayName("한 건이 거부돼도 나머지는 저장한다")
        void partialSuccess() {
            givenRegisteredDevice();
            given(detectionMapper.findRobotRefByDeviceId("JIRI-CAM-99")).willReturn(Optional.empty());
            // 신규 저장이므로 upsert 전 조회는 비어 있고, 그 뒤 조회에서 id 가 나온다
            given(detectionMapper.findIdBySourceEventId("evt-1"))
                    .willReturn(Optional.empty(), Optional.of(100L));
            given(detectionMapper.findIdBySourceEventId("evt-3"))
                    .willReturn(Optional.empty(), Optional.of(101L));

            OffsetDateTime at = OffsetDateTime.parse("2026-06-14T22:49:56Z");
            DetectionIngestResponse response = service.ingest(List.of(
                    event("evt-1", DEVICE, at),
                    event("evt-2", "JIRI-CAM-99", at),
                    event("evt-3", DEVICE, at)));

            assertThat(response.accepted()).isEqualTo(2);
            assertThat(response.rejected()).isEqualTo(1);
            assertThat(response.results()).extracting("status")
                    .containsExactly("CREATED", "REJECTED", "CREATED");
        }

        /** 예상 못 한 DB 오류도 그 건만 거부하고 배치를 살린다. */
        @Test
        @DisplayName("저장 중 예외가 나도 배치 전체를 죽이지 않는다")
        void survivesUnexpectedError() {
            givenRegisteredDevice();
            willThrow(new RuntimeException("boom")).given(detectionMapper).upsert(any());

            DetectionIngestResponse response = service.ingest(
                    List.of(event("evt-1", DEVICE, OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            assertThat(response.rejected()).isEqualTo(1);
            assertThat(response.results().get(0).error().code()).isEqualTo("INTERNAL_ERROR");
        }

        @Test
        @DisplayName("빈 배치는 정상 응답이다")
        void emptyBatch() {
            DetectionIngestResponse response = service.ingest(List.of());

            assertThat(response.accepted()).isZero();
            assertThat(response.rejected()).isZero();
            assertThat(response.results()).isEmpty();
        }
    }

    @Nested
    @DisplayName("멱등성")
    class Idempotency {

        /** 재전송이 안전해야 Core AI 가 타임아웃에 배치를 통째로 다시 보낼 수 있다. */
        @Test
        @DisplayName("이미 있는 eventId 는 UPDATED 로 응답한다")
        void reportsUpdatedOnDuplicate() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1")).willReturn(Optional.of(100L));

            DetectionIngestResponse response = service.ingest(
                    List.of(event("evt-1", DEVICE, OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            assertThat(response.accepted()).isEqualTo(1);
            assertThat(response.results().get(0).status()).isEqualTo("UPDATED");
            assertThat(response.results().get(0).detectionId()).isEqualTo(100L);
        }

        /**
         * 신규/재전송 판단을 upsert 의 affected rows 로 하면 안 된다.
         * Connector/J 가 기본으로 "매칭된 행 수" 를 돌려줘서 재전송에도 1 이 나오고,
         * 그러면 재전송이 전부 CREATED 로 보고된다(실측으로 확인한 함정).
         * 그래서 upsert "전" 조회로 판단한다 — 이 테스트가 그 순서를 고정한다.
         */
        @Test
        @DisplayName("처음 보는 eventId 는 CREATED 로 응답한다")
        void reportsCreatedOnFirstSight() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1"))
                    .willReturn(Optional.empty(), Optional.of(100L));

            DetectionIngestResponse response = service.ingest(
                    List.of(event("evt-1", DEVICE, OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            assertThat(response.accepted()).isEqualTo(1);
            assertThat(response.results().get(0).status()).isEqualTo("CREATED");
            assertThat(response.results().get(0).detectionId()).isEqualTo(100L);
        }
    }

    /**
     * 미지 종 자동 등록 (TODO.md A-18).
     *
     * <p>검수 정정 경로에만 붙어 있고 <b>수신 경로에는 빠져 있던</b> 것을 채웠다.
     * Core AI 어휘는 릴리스마다 바뀌므로(BioCLIP 라벨 집합) 새 종은 반드시 온다 —
     * 등록이 빠지면 그 종만 차트에서 색이 NULL 이다.
     */
    @Nested
    @DisplayName("미지 종 자동 등록")
    class SpeciesAutoRegistration {

        @Test
        @DisplayName("수신한 종을 마스터에 등록한다")
        void registersSpeciesOnIngest() {
            givenRegisteredDevice();
            given(detectionMapper.findIdBySourceEventId("evt-1"))
                    .willReturn(Optional.empty(), Optional.of(100L));

            service.ingest(List.of(event("evt-1", DEVICE, OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            verify(speciesService).registerIfAbsent("water_deer");
        }

        /**
         * 미등록 장치는 저장 자체가 안 되므로 종만 마스터에 남으면 안 된다 —
         * 아무도 쓰지 않는 종이 필터 목록을 어지럽힌다.
         */
        @Test
        @DisplayName("거부된 건의 종은 등록하지 않는다")
        void skipsRejectedEvent() {
            given(detectionMapper.findRobotRefByDeviceId("JIRI-CAM-99")).willReturn(Optional.empty());

            service.ingest(List.of(
                    event("evt-1", "JIRI-CAM-99", OffsetDateTime.parse("2026-06-14T22:49:56Z"))));

            verify(speciesService, never()).registerIfAbsent(any());
        }
    }
}
