package com.waildscope.backend.domain.individual.service;

import com.waildscope.backend.domain.detection.mapper.DetectionMapper;
import com.waildscope.backend.domain.individual.dto.AssignIndividualResponse;
import com.waildscope.backend.domain.individual.dto.CreateIndividualRequest;
import com.waildscope.backend.domain.individual.dto.IndividualCreatedResponse;
import com.waildscope.backend.domain.individual.dto.IndividualSearchCondition;
import com.waildscope.backend.domain.individual.dto.IndividualSummaryResponse;
import com.waildscope.backend.domain.individual.dto.MergeIndividualRequest;
import com.waildscope.backend.domain.individual.dto.MergeIndividualResponse;
import com.waildscope.backend.domain.individual.dto.UpdateIndividualRequest;
import com.waildscope.backend.domain.individual.mapper.IndividualMapper;
import com.waildscope.backend.domain.individual.vo.AnimalIndividual;
import com.waildscope.backend.domain.individual.vo.IndividualStatus;
import com.waildscope.backend.domain.species.service.SpeciesService;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.common.PageResponse;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들만 검증한다:
 * 남의 팀 개체·감지 차단, 파생값(seenCount) 재계산 누락, 병합의 자기참조·사슬,
 * 라벨 번호 재사용, 별명이 조용히 지워지는 것.
 */
@ExtendWith(MockitoExtension.class)
class IndividualServiceTest {

    private static final Long TEAM_ID = 4L;
    private static final Long OTHER_TEAM_ID = 99L;
    private static final Long USER_ID = 7L;
    private static final Long INDIVIDUAL_ID = 31L;
    private static final Long DETECTION_ID = 4821L;

    @Mock IndividualMapper individualMapper;
    @Mock DetectionMapper detectionMapper;
    @Mock TeamService teamService;
    @Mock SpeciesService speciesService;
    @InjectMocks IndividualService service;

    private static AnimalIndividual individual(Long id, Long teamId, IndividualStatus status) {
        return AnimalIndividual.builder()
                .id(id).teamId(teamId).species("water_deer")
                .label("water_deer_3").status(status).build();
    }

    private static DetectionMapper.IndividualRef detection(Long teamId, Long individualId) {
        return new DetectionMapper.IndividualRef(DETECTION_ID, teamId, individualId);
    }

    @Nested
    @DisplayName("목록 (6.1)")
    class Search {

        @Test
        @DisplayName("건수가 0이면 목록 쿼리를 돌리지 않는다")
        void skipsQueryWhenEmpty() {
            IndividualSearchCondition condition =
                    IndividualSearchCondition.of(TEAM_ID, null, null, null, null, null, 0, 24);
            given(individualMapper.countBy(condition)).willReturn(0L);

            PageResponse<IndividualSummaryResponse> result =
                    service.search(condition, 0, 24, USER_ID);

            assertThat(result.items()).isEmpty();
            assertThat(result.totalElements()).isZero();
            verify(individualMapper, never()).search(any());
        }

        @Test
        @DisplayName("비소속 팀이면 조회 자체가 막힌다")
        void blocksNonMember() {
            IndividualSearchCondition condition =
                    IndividualSearchCondition.of(TEAM_ID, null, null, null, null, null, 0, 24);
            willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM))
                    .given(teamService).requireMember(TEAM_ID, USER_ID);

            assertThatThrownBy(() -> service.search(condition, 0, 24, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

            verify(individualMapper, never()).countBy(any());
        }

        @Test
        @DisplayName("기간을 둘 다 줘야 기간 집계로 간다 — 하나만 오면 누적값을 쓴다")
        void periodNeedsBothBounds() {
            var onlyFrom = IndividualSearchCondition.of(
                    TEAM_ID, null, null, null, LocalDateTime.now(), null, 0, 24);
            assertThat(onlyFrom.hasPeriod()).isFalse();

            var both = IndividualSearchCondition.of(
                    TEAM_ID, null, null, null,
                    LocalDateTime.now(), LocalDateTime.now(), 0, 24);
            assertThat(both.hasPeriod()).isTrue();
        }

        @Test
        @DisplayName("★ 검색어의 LIKE 와일드카드를 문자로 되돌린다 — '%' 하나가 전체 일치가 되면 안 된다")
        void escapesLikeWildcards() {
            var condition = IndividualSearchCondition.of(
                    TEAM_ID, null, "100%_a", null, null, null, 0, 24);

            assertThat(condition.q()).isEqualTo("100!%!_a");
        }
    }

    @Nested
    @DisplayName("생성 (6.2)")
    class Create {

        private CreateIndividualRequest request(Long detectionId) {
            return new CreateIndividualRequest(TEAM_ID, "Water_Deer", " 뿔 갈라진 고라니 ", detectionId);
        }

        /** insert 는 PK 를 back-fill 한다. 목이라 직접 채워 준다. */
        private void givenInsertAssignsId() {
            willAnswer(inv -> {
                ReflectionTestUtils.setField(inv.getArgument(0, AnimalIndividual.class), "id", INDIVIDUAL_ID);
                return null;
            }).given(individualMapper).insert(any());
        }

        @Test
        @DisplayName("라벨은 {species}_{n} 으로 채번하고 종을 소문자로 정규화한다")
        void generatesLabel() {
            given(individualMapper.countByTeamAndSpecies(TEAM_ID, "water_deer")).willReturn(2);
            givenInsertAssignsId();

            IndividualCreatedResponse response = service.create(request(null), USER_ID);

            assertThat(response.label()).isEqualTo("water_deer_3");
            assertThat(response.species()).isEqualTo("water_deer");
            assertThat(response.nickname()).isEqualTo("뿔 갈라진 고라니");
            assertThat(response.seenCount()).isZero();
        }

        @Test
        @DisplayName("마스터에 없는 종은 자동 등록한다 — 안 하면 이 종만 차트에서 색이 빠진다")
        void registersSpecies() {
            given(individualMapper.countByTeamAndSpecies(anyLong(), anyString())).willReturn(0);
            givenInsertAssignsId();

            service.create(request(null), USER_ID);

            verify(speciesService).registerIfAbsent("water_deer");
        }

        @Test
        @DisplayName("detectionId 를 주면 연결하고 파생값을 다시 센다")
        void linksDetection() {
            given(individualMapper.countByTeamAndSpecies(anyLong(), anyString())).willReturn(0);
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(TEAM_ID, null)));
            givenInsertAssignsId();

            IndividualCreatedResponse response = service.create(request(DETECTION_ID), USER_ID);

            assertThat(response.seenCount()).isEqualTo(1);
            verify(detectionMapper).updateIndividual(DETECTION_ID, INDIVIDUAL_ID);
            verify(individualMapper).refreshStats(INDIVIDUAL_ID);
        }

        @Test
        @DisplayName("★ 남의 팀 감지는 연결할 수 없다 — 개체를 만들기 전에 막는다")
        void rejectsForeignDetection() {
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(OTHER_TEAM_ID, null)));

            assertThatThrownBy(() -> service.create(request(DETECTION_ID), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

            verify(individualMapper, never()).insert(any());
        }

        @Test
        @DisplayName("라벨이 충돌하면 다시 세서 재시도한다")
        void retriesOnLabelCollision() {
            given(individualMapper.countByTeamAndSpecies(TEAM_ID, "water_deer"))
                    .willReturn(2)
                    .willReturn(3);
            willThrow(new DuplicateKeyException("uk_indiv_label"))
                    .willAnswer(inv -> {
                        ReflectionTestUtils.setField(inv.getArgument(0, AnimalIndividual.class), "id", INDIVIDUAL_ID);
                        return null;
                    })
                    .given(individualMapper).insert(any());

            IndividualCreatedResponse response = service.create(request(null), USER_ID);

            assertThat(response.label()).isEqualTo("water_deer_4");
        }
    }

    @Nested
    @DisplayName("수정 (6.3)")
    class Update {

        @Test
        @DisplayName("★ 별명을 안 보내면 SET 절에서 빠진다 — 상태만 바꾸다 별명이 지워지면 안 된다")
        void keepsNicknameWhenAbsent() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findSummaryById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(summary()));

            service.update(INDIVIDUAL_ID,
                    new UpdateIndividualRequest(null, IndividualStatus.CONFIRMED), USER_ID);

            verify(individualMapper).update(INDIVIDUAL_ID, false, null, "CONFIRMED");
        }

        @Test
        @DisplayName("빈 문자열은 별명 해제다")
        void clearsNicknameOnBlank() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findSummaryById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(summary()));

            service.update(INDIVIDUAL_ID, new UpdateIndividualRequest("", null), USER_ID);

            verify(individualMapper).update(INDIVIDUAL_ID, true, null, null);
        }

        @Test
        @DisplayName("★ MERGED 는 수정 API 로 지정할 수 없다 — 병합 API 전용이다")
        void rejectsMergedStatus() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));

            assertThatThrownBy(() -> service.update(INDIVIDUAL_ID,
                    new UpdateIndividualRequest(null, IndividualStatus.MERGED), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(individualMapper, never()).update(anyLong(), anyBoolean(), any(), any());
        }

        @Test
        @DisplayName("없는 개체는 404")
        void notFound() {
            given(individualMapper.findById(INDIVIDUAL_ID)).willReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(INDIVIDUAL_ID,
                    new UpdateIndividualRequest("x", null), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INDIVIDUAL_NOT_FOUND);
        }

        private IndividualSummaryResponse summary() {
            return new IndividualSummaryResponse(INDIVIDUAL_ID, "water_deer", "water_deer_3",
                    null, IndividualStatus.CONFIRMED, 0, null, null);
        }
    }

    @Nested
    @DisplayName("감지에 개체 지정 (6.4)")
    class Assign {

        @Test
        @DisplayName("★ 개체를 옮기면 이전 개체의 통계도 다시 센다 — 안 하면 seenCount 가 영구히 부푼다")
        void refreshesBothSides() {
            Long previousId = 12L;
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(TEAM_ID, previousId)));
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.CONFIRMED)));

            AssignIndividualResponse response = service.assign(DETECTION_ID, INDIVIDUAL_ID, USER_ID);

            assertThat(response.individualLabel()).isEqualTo("water_deer_3");
            verify(individualMapper).refreshStats(previousId);
            verify(individualMapper).refreshStats(INDIVIDUAL_ID);
        }

        @Test
        @DisplayName("해제(null)해도 이전 개체의 통계를 다시 센다")
        void refreshesOnUnassign() {
            Long previousId = 12L;
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(TEAM_ID, previousId)));

            AssignIndividualResponse response = service.assign(DETECTION_ID, null, USER_ID);

            assertThat(response.individualId()).isNull();
            assertThat(response.individualLabel()).isNull();
            verify(detectionMapper).updateIndividual(DETECTION_ID, null);
            verify(individualMapper).refreshStats(previousId);
        }

        @Test
        @DisplayName("같은 개체를 다시 지정하면 재계산은 한 번만 돈다")
        void refreshesOnceWhenUnchanged() {
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(TEAM_ID, INDIVIDUAL_ID)));
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.CONFIRMED)));

            service.assign(DETECTION_ID, INDIVIDUAL_ID, USER_ID);

            verify(individualMapper, org.mockito.Mockito.times(1)).refreshStats(INDIVIDUAL_ID);
        }

        @Test
        @DisplayName("★ 남의 팀 개체에는 붙일 수 없다 — 두 팀의 집계가 섞인다")
        void rejectsCrossTeamLink() {
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(TEAM_ID, null)));
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, OTHER_TEAM_ID, IndividualStatus.CONFIRMED)));

            assertThatThrownBy(() -> service.assign(DETECTION_ID, INDIVIDUAL_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

            verify(detectionMapper, never()).updateIndividual(anyLong(), any());
        }

        @Test
        @DisplayName("병합된 개체에는 붙일 수 없다")
        void rejectsMergedTarget() {
            given(detectionMapper.findIndividualRefById(DETECTION_ID))
                    .willReturn(Optional.of(detection(TEAM_ID, null)));
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.MERGED)));

            assertThatThrownBy(() -> service.assign(DETECTION_ID, INDIVIDUAL_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);
        }

        @Test
        @DisplayName("없는 감지는 404")
        void detectionNotFound() {
            given(detectionMapper.findIndividualRefById(DETECTION_ID)).willReturn(Optional.empty());

            assertThatThrownBy(() -> service.assign(DETECTION_ID, INDIVIDUAL_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DETECTION_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("병합 (6.5)")
    class Merge {

        private final Long targetId = 44L;

        @Test
        @DisplayName("감지를 옮기고 원본은 MERGED 로 남긴다 — 삭제하지 않는다")
        void movesAndMarks() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findById(targetId))
                    .willReturn(Optional.of(individual(targetId, TEAM_ID, IndividualStatus.CONFIRMED)));
            given(detectionMapper.moveIndividual(INDIVIDUAL_ID, targetId)).willReturn(6);

            MergeIndividualResponse response =
                    service.merge(INDIVIDUAL_ID, new MergeIndividualRequest(targetId), USER_ID);

            assertThat(response.mergedFrom()).isEqualTo(INDIVIDUAL_ID);
            assertThat(response.mergedInto()).isEqualTo(targetId);
            assertThat(response.movedDetectionCount()).isEqualTo(6);
            verify(individualMapper).markMerged(INDIVIDUAL_ID, targetId);
        }

        @Test
        @DisplayName("★ 감지를 먼저 옮기고 그 다음 MERGED 로 표시한다 — 순서가 반대면 감지가 사라진 개체를 가리킨다")
        void movesBeforeMarking() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findById(targetId))
                    .willReturn(Optional.of(individual(targetId, TEAM_ID, IndividualStatus.CONFIRMED)));

            service.merge(INDIVIDUAL_ID, new MergeIndividualRequest(targetId), USER_ID);

            InOrder order = inOrder(detectionMapper, individualMapper);
            order.verify(detectionMapper).moveIndividual(INDIVIDUAL_ID, targetId);
            order.verify(individualMapper).markMerged(INDIVIDUAL_ID, targetId);
        }

        @Test
        @DisplayName("★ 자기 자신과는 병합할 수 없다 — 감지가 통째로 사라지는데 에러가 안 난다")
        void rejectsSelfMerge() {
            assertThatThrownBy(() -> service.merge(INDIVIDUAL_ID,
                    new MergeIndividualRequest(INDIVIDUAL_ID), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(detectionMapper, never()).moveIndividual(anyLong(), anyLong());
        }

        @Test
        @DisplayName("★ 이미 병합된 개체를 대상으로 삼을 수 없다 — A→B→C 사슬이 생긴다")
        void rejectsMergedTarget() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findById(targetId))
                    .willReturn(Optional.of(individual(targetId, TEAM_ID, IndividualStatus.MERGED)));

            assertThatThrownBy(() -> service.merge(INDIVIDUAL_ID,
                    new MergeIndividualRequest(targetId), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(detectionMapper, never()).moveIndividual(anyLong(), anyLong());
        }

        @Test
        @DisplayName("★ 다른 팀 개체와는 병합할 수 없다")
        void rejectsCrossTeamMerge() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findById(targetId))
                    .willReturn(Optional.of(individual(targetId, OTHER_TEAM_ID, IndividualStatus.CONFIRMED)));

            assertThatThrownBy(() -> service.merge(INDIVIDUAL_ID,
                    new MergeIndividualRequest(targetId), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);
        }

        @Test
        @DisplayName("양쪽 개체의 파생값을 모두 다시 센다")
        void refreshesBoth() {
            given(individualMapper.findById(INDIVIDUAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.findById(targetId))
                    .willReturn(Optional.of(individual(targetId, TEAM_ID, IndividualStatus.CONFIRMED)));

            service.merge(INDIVIDUAL_ID, new MergeIndividualRequest(targetId), USER_ID);

            verify(individualMapper).refreshStats(INDIVIDUAL_ID);
            verify(individualMapper).refreshStats(targetId);
        }
    }

    /**
     * Core AI animalId 해석 (수신 경로). 계약 4장.
     *
     * <p>여기가 틀리면 <b>화면에 아무 증상이 없다</b> — 개체 카드가 중복으로 생기거나
     * 목록에서 사라진 MERGED 개체에 감지가 조용히 쌓인다. 에러도 로그도 안 난다.
     */
    @Nested
    @DisplayName("Core AI 개체 해석")
    class ResolveFromCoreAi {

        private static final String ANIMAL_ID = "animal-abc";

        private AnimalIndividual merged(Long id, Long mergedIntoId) {
            return AnimalIndividual.builder()
                    .id(id).teamId(TEAM_ID).species("water_deer").label("water_deer_" + id)
                    .status(IndividualStatus.MERGED).mergedIntoId(mergedIntoId).build();
        }

        /** 지금은 animalId 가 거의 안 오는 게 정상이다. 그때 DB 를 두드릴 이유가 없다. */
        @Test
        @DisplayName("animalId 가 없으면 조회조차 하지 않는다")
        void returnsNullWithoutAnimalId() {
            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", null)).isNull();
            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", "  ")).isNull();

            verify(individualMapper, never()).findBySourceAnimalId(anyLong(), anyString());
            verify(individualMapper, never()).insert(any());
        }

        @Test
        @DisplayName("이미 있는 개체면 그대로 재사용한다")
        void reusesExisting() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willReturn(Optional.of(individual(INDIVIDUAL_ID, TEAM_ID, IndividualStatus.CONFIRMED)));

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID))
                    .isEqualTo(INDIVIDUAL_ID);
            verify(individualMapper, never()).insert(any());
        }

        /**
         * ★ 사람이 A 를 B 로 합쳤는데 Core AI 가 아직 모르고 A 의 animalId 로 계속 보내는
         * 상황이 정상이다(저쪽 merge map 반영에 지연이 있다). 사슬을 안 따라가면 새 감지가
         * 목록에서 사라진 MERGED 개체에 쌓여 화면에 아무것도 안 나온다.
         */
        @Test
        @DisplayName("MERGED 개체면 합쳐진 대상까지 따라간다")
        void followsMergeChain() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willReturn(Optional.of(merged(10L, 20L)));
            given(individualMapper.findById(20L))
                    .willReturn(Optional.of(individual(20L, TEAM_ID, IndividualStatus.CONFIRMED)));

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID)).isEqualTo(20L);
        }

        /**
         * A→B 뒤에 B→C 가 가능하다 — 병합 API 는 <b>대상</b>이 MERGED 인 것만 막는다.
         * 한 칸만 따라가면 여전히 MERGED 인 B 에 붙는다.
         */
        @Test
        @DisplayName("2단 이상 사슬도 끝까지 따라간다")
        void followsMultiHopChain() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willReturn(Optional.of(merged(10L, 20L)));
            given(individualMapper.findById(20L)).willReturn(Optional.of(merged(20L, 30L)));
            given(individualMapper.findById(30L))
                    .willReturn(Optional.of(individual(30L, TEAM_ID, IndividualStatus.CONFIRMED)));

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID)).isEqualTo(30L);
        }

        /** 데이터가 깨져 순환이면 무한 루프다. 상한에 걸려도 응답은 나와야 한다. */
        @Test
        @DisplayName("사슬이 순환이어도 무한 루프에 빠지지 않는다")
        void survivesCyclicChain() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willReturn(Optional.of(merged(10L, 20L)));
            given(individualMapper.findById(20L)).willReturn(Optional.of(merged(20L, 10L)));
            given(individualMapper.findById(10L)).willReturn(Optional.of(merged(10L, 20L)));

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID)).isNotNull();
        }

        /** 병합 대상이 사라졌으면 한 칸 못 가더라도 마지막 개체에 붙인다. 아예 못 붙이는 것보다 낫다. */
        @Test
        @DisplayName("병합 대상을 못 찾으면 원래 개체를 쓴다")
        void fallsBackWhenMergeTargetMissing() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willReturn(Optional.of(merged(10L, 20L)));
            given(individualMapper.findById(20L)).willReturn(Optional.empty());

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID)).isEqualTo(10L);
        }

        /**
         * AI 가 붙였다는 것과 사람이 확인했다는 것은 다르다. re-ID 는 반드시 틀리므로
         * 연구자가 카드에서 "미확인" 배지를 보고 판단할 수 있어야 한다.
         */
        @Test
        @DisplayName("처음 오는 animalId 는 UNCONFIRMED 로 새로 만든다")
        void createsNewIndividual() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID)).willReturn(Optional.empty());
            given(individualMapper.countByTeamAndSpecies(TEAM_ID, "leopard_cat")).willReturn(2);
            willAnswer(inv -> {
                ReflectionTestUtils.setField(inv.getArgument(0, AnimalIndividual.class), "id", 77L);
                return null;
            }).given(individualMapper).insert(any());

            assertThat(service.resolveFromCoreAi(TEAM_ID, "leopard_cat", ANIMAL_ID)).isEqualTo(77L);

            org.mockito.ArgumentCaptor<AnimalIndividual> captor =
                    org.mockito.ArgumentCaptor.forClass(AnimalIndividual.class);
            verify(individualMapper).insert(captor.capture());
            assertThat(captor.getValue().getSourceAnimalId()).isEqualTo(ANIMAL_ID);
            assertThat(captor.getValue().getStatus()).isEqualTo(IndividualStatus.UNCONFIRMED);
            assertThat(captor.getValue().getLabel()).isEqualTo("leopard_cat_3");
            // 마스터에 없는 종이면 차트에서 그 종만 색이 빠진다 (A-18).
            verify(speciesService).registerIfAbsent("leopard_cat");
        }

        /**
         * ★ 같은 배치 안에 같은 개체의 트랙이 여럿 있는 게 정상이라 실제로 부딪힌다.
         * uk_indiv_source 위반을 라벨 충돌로 오해해 재시도 루프에 넣으면 3번 헛돌고 500 이 난다.
         */
        @Test
        @DisplayName("동시 생성으로 uk_indiv_source 가 걸리면 먼저 만든 개체를 쓴다")
        void reusesWinnerOnSourceConflict() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willReturn(Optional.empty(),
                            Optional.of(individual(88L, TEAM_ID, IndividualStatus.UNCONFIRMED)));
            given(individualMapper.countByTeamAndSpecies(TEAM_ID, "water_deer")).willReturn(0);
            willThrow(new DuplicateKeyException("Duplicate entry for key 'uk_indiv_source'"))
                    .given(individualMapper).insert(any());

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID)).isEqualTo(88L);
            // 라벨 재시도 루프에 삼켜졌다면 insert 가 3번 불린다.
            verify(individualMapper).insert(any());
        }

        /**
         * 개체 연결은 부가 정보지 관측이 아니다. 여기서 예외가 새면 멀쩡한 감지가 통째로
         * 거부돼 SQS 로 되돌아가고, 재배달돼도 같은 곳에서 또 터진다.
         */
        @Test
        @DisplayName("DB 오류가 나도 예외를 던지지 않고 null 을 준다")
        void swallowsFailure() {
            given(individualMapper.findBySourceAnimalId(TEAM_ID, ANIMAL_ID))
                    .willThrow(new IllegalStateException("커넥션 끊김"));

            assertThat(service.resolveFromCoreAi(TEAM_ID, "water_deer", ANIMAL_ID)).isNull();
        }
    }
}
