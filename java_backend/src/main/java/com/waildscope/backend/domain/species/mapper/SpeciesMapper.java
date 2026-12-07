package com.waildscope.backend.domain.species.mapper;

import com.waildscope.backend.domain.species.dto.SpeciesResponse;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface SpeciesMapper {

    /** 전체 마스터. 아직 탐지되지 않은 종도 포함한다 (필터 목록용). */
    List<SpeciesResponse> findAll();

    /**
     * 해당 팀에서 <b>실제 탐지된 종만</b> + 건수.
     *
     * <p>마스터에 없는 코드가 와도 빠지지 않는다 — AI 어휘가 미확정이라
     * 이 폴백이 없으면 새 종이 들어올 때마다 화면에서 사라진다.
     */
    List<SpeciesResponse> findObservedByTeamId(@Param("teamId") Long teamId);

    boolean existsByCode(@Param("code") String code);

    /** 단건. 등록·수정 응답에 쓴다. {@code count} 는 팀 집계가 아니라 항상 null 이다. */
    Optional<SpeciesResponse> findByCode(@Param("code") String code);

    /** 새 종에 줄 다음 순서. 비어 있으면 0. */
    int findMaxDisplayOrder();

    /**
     * 미지 종 자동 등록 (TODO.md A-18).
     *
     * <p>{@code INSERT IGNORE} 다 — 두 사람이 같은 새 종을 동시에 정정해도 터지지 않는다.
     * PK 가 {@code code} 라 뒤에 온 쪽은 조용히 무시된다.
     */
    void insertIfAbsent(@Param("code") String code,
                        @Param("displayOrder") int displayOrder);

    /**
     * 국명을 받아 등록한다 (POST /species).
     *
     * <p>{@link #insertIfAbsent} 와 나눠 둔 이유: 저쪽은 {@code INSERT IGNORE} 라
     * <b>이미 있으면 조용히 삼킨다.</b> 자동 등록에는 그게 맞지만(동시에 같은 종이 와도
     * 터지면 안 된다) 사용자가 명시적으로 "새로 만들겠다" 고 누른 요청까지 삼키면
     * <b>등록됐다고 생각하는데 국명은 안 바뀐 채</b>로 끝난다.
     */
    void insertWithLabel(@Param("code") String code,
                         @Param("nameKo") String nameKo,
                         @Param("displayOrder") int displayOrder);

    /**
     * 국명 수정 (PUT /species/{code}).
     *
     * @return 바뀐 행 수. 0 이면 그 코드가 없다는 뜻이다
     */
    int updateNameKo(@Param("code") String code, @Param("nameKo") String nameKo);
}
