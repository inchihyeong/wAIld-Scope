package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.DetectionVerificationRequest;
import com.waildscope.backend.domain.detection.dto.DetectionVerificationResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.detection.vo.VerificationStatus;
import com.waildscope.backend.domain.species.service.SpeciesService;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들 — 남의 팀 건 검수 차단, 원본 종 보존,
 * 상태를 바꿨을 때 정정값이 남아 통계와 어긋나는 것.
 */
@ExtendWith(MockitoExtension.class)
class DetectionVerificationServiceTest {

    private static final Long DETECTION_ID = 4821L;
    private static final Long TEAM_ID = 4L;
    private static final Long USER_ID = 7L;

    @Mock DetectionMapper detectionMapper;
    @Mock SpeciesService speciesService;
    @Mock TeamService teamService;
    @InjectMocks DetectionVerificationService service;

    private static DetectionMapper.VerificationRow row(String status, String species) {
        return new DetectionMapper.VerificationRow(DETECTION_ID, TEAM_ID, status,
                species, "raccoon_dog", USER_ID, "이민수",
                LocalDateTime.parse("2026-07-30T05:12:00"));
    }

    /** 조회는 검수 전·후로 두 번 불린다. 두 번째가 응답의 근거다. */
    private void givenRow(String beforeStatus, String afterStatus, String afterSpecies) {
        given(detectionMapper.findVerificationById(DETECTION_ID))
                .willReturn(Optional.of(row(beforeStatus, "raccoon_dog")))
                .willReturn(Optional.of(row(afterStatus, afterSpecies)));
    }

    private static DetectionVerificationRequest request(VerificationStatus status, String species) {
        return new DetectionVerificationRequest(status, species);
    }

    @Nested
    @DisplayName("권한·존재")
    class Access {

        @Test
        @DisplayName("없는 건은 404 다")
        void notFound() {
            given(detectionMapper.findVerificationById(DETECTION_ID)).willReturn(Optional.empty());

            assertThatThrownBy(() -> service.verify(DETECTION_ID,
                    request(VerificationStatus.VERIFIED, null), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DETECTION_NOT_FOUND);
        }

        /** 뚫리면 남의 팀 관측 기록을 지워버릴 수 있다. */
        @Test
        @DisplayName("팀원이 아니면 아무것도 쓰지 않는다")
        void blocksNonMember() {
            given(detectionMapper.findVerificationById(DETECTION_ID))
                    .willReturn(Optional.of(row("UNVERIFIED", "raccoon_dog")));
            willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM, "소속 팀이 아닙니다."))
                    .given(teamService).requireMember(TEAM_ID, USER_ID);

            assertThatThrownBy(() -> service.verify(DETECTION_ID,
                    request(VerificationStatus.FALSE_POSITIVE, null), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

            verify(detectionMapper, never()).updateVerification(any(), any(), any(), any(), any());
            verify(speciesService, never()).registerIfAbsent(anyString());
        }

        /** 검증이 먼저다 — 잘못된 요청으로 DB 를 때릴 이유가 없다. */
        @Test
        @DisplayName("CORRECTED 인데 species 가 없으면 조회조차 하지 않는다")
        void rejectsBeforeTouchingDb() {
            assertThatThrownBy(() -> service.verify(DETECTION_ID,
                    request(VerificationStatus.CORRECTED, null), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(detectionMapper, never()).findVerificationById(any());
        }
    }

    @Nested
    @DisplayName("정정 (CORRECTED)")
    class Correct {

        @Test
        @DisplayName("정정값만 저장하고 원본 종은 건드리지 않는다")
        void savesCorrectionWithoutTouchingOriginal() {
            givenRow("UNVERIFIED", "CORRECTED", "water_deer");
            given(speciesService.registerIfAbsent("water_deer")).willReturn(false);

            DetectionVerificationResponse response = service.verify(DETECTION_ID,
                    request(VerificationStatus.CORRECTED, "water_deer"), USER_ID);

            verify(detectionMapper).updateVerification(
                    eq(DETECTION_ID), eq("CORRECTED"), eq("water_deer"), eq(USER_ID), any());
            assertThat(response.species()).isEqualTo("water_deer");
            assertThat(response.originalSpecies()).isEqualTo("raccoon_dog");
        }

        @Test
        @DisplayName("자유 입력을 정규화해서 저장한다")
        void normalizesFreeText() {
            givenRow("UNVERIFIED", "CORRECTED", "water_deer");
            given(speciesService.registerIfAbsent("water_deer")).willReturn(false);

            service.verify(DETECTION_ID, request(VerificationStatus.CORRECTED, " Water Deer "), USER_ID);

            verify(detectionMapper).updateVerification(
                    any(), any(), eq("water_deer"), any(), any());
        }

        /** 등록 안 하면 이 종만 차트에서 색이 없다 (A-18). */
        @Test
        @DisplayName("마스터에 없는 종이면 등록하고 speciesCreated=true 를 준다")
        void registersUnknownSpecies() {
            givenRow("UNVERIFIED", "CORRECTED", "eurasian_otter");
            given(speciesService.registerIfAbsent("eurasian_otter")).willReturn(true);

            DetectionVerificationResponse response = service.verify(DETECTION_ID,
                    request(VerificationStatus.CORRECTED, "eurasian_otter"), USER_ID);

            assertThat(response.speciesCreated()).isTrue();
        }

        @Test
        @DisplayName("이미 있는 종이면 speciesCreated=false 다")
        void knownSpeciesIsNotCreated() {
            givenRow("UNVERIFIED", "CORRECTED", "water_deer");
            given(speciesService.registerIfAbsent("water_deer")).willReturn(false);

            DetectionVerificationResponse response = service.verify(DETECTION_ID,
                    request(VerificationStatus.CORRECTED, "water_deer"), USER_ID);

            assertThat(response.speciesCreated()).isFalse();
        }
    }

    @Nested
    @DisplayName("다른 상태로 바꿀 때")
    class OtherStatuses {

        /**
         * ★ 정정을 남겨두면 상태는 "AI 가 맞다" 인데 통계는 사람이 고친 종으로 센다.
         * 화면과 숫자가 어긋나는데 예외는 안 난다 — 조용히 틀리는 종류다.
         */
        @Test
        @DisplayName("VERIFIED 로 바꾸면 이전 정정값을 지운다")
        void verifiedClearsPreviousCorrection() {
            givenRow("CORRECTED", "VERIFIED", "raccoon_dog");

            service.verify(DETECTION_ID, request(VerificationStatus.VERIFIED, null), USER_ID);

            verify(detectionMapper).updateVerification(
                    eq(DETECTION_ID), eq("VERIFIED"), isNull(), eq(USER_ID), any());
            verify(speciesService, never()).registerIfAbsent(anyString());
        }

        @Test
        @DisplayName("FALSE_POSITIVE 도 정정값을 지운다")
        void falsePositiveClearsCorrection() {
            givenRow("CORRECTED", "FALSE_POSITIVE", "raccoon_dog");

            service.verify(DETECTION_ID, request(VerificationStatus.FALSE_POSITIVE, null), USER_ID);

            verify(detectionMapper).updateVerification(
                    any(), eq("FALSE_POSITIVE"), isNull(), eq(USER_ID), any());
        }

        /** 검수 기록을 남긴 채 미검수로 되돌리면 검수율이 실제와 어긋난다. */
        @Test
        @DisplayName("UNVERIFIED 로 되돌리면 검수자·검수시각까지 지운다")
        void revertClearsReviewer() {
            givenRow("CORRECTED", "UNVERIFIED", "raccoon_dog");

            service.verify(DETECTION_ID, request(VerificationStatus.UNVERIFIED, null), USER_ID);

            verify(detectionMapper).updateVerification(
                    eq(DETECTION_ID), eq("UNVERIFIED"), isNull(), isNull(), isNull());
        }

        @Test
        @DisplayName("CORRECTED 가 아닌데 species 를 보내면 400 이다")
        void rejectsSpeciesOnNonCorrected() {
            assertThatThrownBy(() -> service.verify(DETECTION_ID,
                    request(VerificationStatus.VERIFIED, "water_deer"), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(detectionMapper, never()).updateVerification(any(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("응답")
    class Response {

        @Test
        @DisplayName("검수자를 객체로 접어서 준다")
        void foldsVerifier() {
            givenRow("UNVERIFIED", "VERIFIED", "raccoon_dog");

            DetectionVerificationResponse response = service.verify(DETECTION_ID,
                    request(VerificationStatus.VERIFIED, null), USER_ID);

            assertThat(response.verifiedBy().id()).isEqualTo(USER_ID);
            assertThat(response.verifiedBy().name()).isEqualTo("이민수");
            assertThat(response.verifiedAt()).isNotNull();
        }

        @Test
        @DisplayName("검수자가 없으면 verifiedBy 는 null 이다")
        void nullVerifierWhenReverted() {
            given(detectionMapper.findVerificationById(DETECTION_ID))
                    .willReturn(Optional.of(row("CORRECTED", "water_deer")))
                    .willReturn(Optional.of(new DetectionMapper.VerificationRow(
                            DETECTION_ID, TEAM_ID, "UNVERIFIED", "raccoon_dog", "raccoon_dog",
                            null, null, null)));

            DetectionVerificationResponse response = service.verify(DETECTION_ID,
                    request(VerificationStatus.UNVERIFIED, null), USER_ID);

            assertThat(response.verifiedBy()).isNull();
            assertThat(response.verifiedAt()).isNull();
        }
    }

    @Nested
    @DisplayName("검수 시각")
    class VerifiedAt {

        /** DB NOW() 를 쓰면 서버 타임존이 어긋날 때 검수 시각만 조용히 밀린다. */
        @Test
        @DisplayName("서버 타임존이 아니라 UTC 로 찍는다")
        void usesUtc() {
            givenRow("UNVERIFIED", "VERIFIED", "raccoon_dog");
            LocalDateTime before = LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1);

            service.verify(DETECTION_ID, request(VerificationStatus.VERIFIED, null), USER_ID);

            org.mockito.ArgumentCaptor<LocalDateTime> captor =
                    org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
            verify(detectionMapper).updateVerification(anyLong(), anyString(), isNull(),
                    anyLong(), captor.capture());

            assertThat(captor.getValue())
                    .isAfter(before)
                    .isBefore(LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(1));
        }
    }
}
