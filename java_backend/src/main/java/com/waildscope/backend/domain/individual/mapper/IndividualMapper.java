package com.waildscope.backend.domain.individual.mapper;

import com.waildscope.backend.domain.individual.dto.IndividualSearchCondition;
import com.waildscope.backend.domain.individual.dto.IndividualSummaryResponse;
import com.waildscope.backend.domain.individual.vo.AnimalIndividual;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface IndividualMapper {

    /** 개체 목록 (6.1). {@code MERGED} 는 조건과 무관하게 빠진다. */
    List<IndividualSummaryResponse> search(@Param("c") IndividualSearchCondition condition);

    /** 위와 같은 조건의 전체 건수. 페이징 응답의 totalElements. */
    long countBy(@Param("c") IndividualSearchCondition condition);

    /** 단건 조회. 권한 판정에 {@code teamId} 가, 병합 판정에 {@code status} 가 필요하다. */
    Optional<AnimalIndividual> findById(@Param("id") Long id);

    /** 응답 1건 (6.3 수정 직후). 목록 항목과 같은 구조를 쓴다. */
    Optional<IndividualSummaryResponse> findSummaryById(@Param("id") Long id);

    /**
     * Core AI 의 {@code animalId} 로 개체를 찾는다 (수신 경로).
     *
     * <p><b>{@code MERGED} 도 걸러내지 않는다.</b> 사람이 병합한 개체를 Core AI 가 아직
     * 모르고 옛 {@code animalId} 로 계속 보낼 수 있는데, 여기서 못 찾은 것으로 처리하면
     * 같은 동물의 개체 카드가 다시 생긴다. 병합 사슬을 따라가는 것은 서비스가 한다.
     */
    Optional<AnimalIndividual> findBySourceAnimalId(@Param("teamId") Long teamId,
                                                    @Param("sourceAnimalId") String sourceAnimalId);

    /**
     * 라벨 채번용 카운트.
     *
     * <p><b>삭제·병합된 개체도 센다.</b> 번호를 재사용하면 옛 개체의 감지 이력이 새 개체 것으로
     * 보인다 — {@code robotUid} 채번과 같은 이유다.
     */
    int countByTeamAndSpecies(@Param("teamId") Long teamId, @Param("species") String species);

    /** 신규 개체. 생성된 PK 를 객체에 back-fill 한다. */
    void insert(@Param("i") AnimalIndividual individual);

    /**
     * 별명·상태 수정 (6.3).
     *
     * <p>{@code changeNickname} 이 false 면 별명 컬럼을 SET 절에서 통째로 뺀다.
     * 안 나누면 상태만 바꾸는 요청이 별명을 null 로 덮어쓴다.
     */
    void update(@Param("id") Long id,
                @Param("changeNickname") boolean changeNickname,
                @Param("nickname") String nickname,
                @Param("status") String status);

    /**
     * 파생값({@code seen_count}·{@code first_seen_at}·{@code last_seen_at})을 detections 에서 다시 계산한다.
     *
     * <p><b>증감 연산을 쓰지 않는 이유</b>: 해제(6.4)와 병합(6.5)이 있어서 +1 로는 못 맞춘다.
     * 한번 어긋나면 어디서 틀어졌는지 추적할 방법이 없고, 연구 데이터라 조용히 틀린 숫자가
     * 제일 나쁘다. 다시 세는 비용은 개체당 감지 수준이라 무시할 만하다.
     *
     * <p><b>{@code FALSE_POSITIVE} 는 빼고 센다.</b> 오탐은 애초에 동물이 아니라
     * 그 개체를 "봤다" 고 할 수 없다. 대시보드 집계와도 같은 기준이다.
     */
    void refreshStats(@Param("id") Long id);

    /** 병합 표시 (6.5). 행을 지우지 않고 판단 이력을 남긴다. */
    void markMerged(@Param("id") Long id, @Param("targetId") Long targetId);
}
