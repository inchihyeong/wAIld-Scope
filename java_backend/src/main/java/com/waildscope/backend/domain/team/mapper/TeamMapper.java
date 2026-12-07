package com.waildscope.backend.domain.team.mapper;

import com.waildscope.backend.domain.team.dto.TeamResponse;
import com.waildscope.backend.domain.team.dto.TeamSummaryResponse;
import com.waildscope.backend.domain.team.vo.Team;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface TeamMapper {

    /** 내 팀 목록 (2.1). 로그인 직후 화면 분기의 기준이라 소속 팀만 반환한다. */
    List<TeamSummaryResponse> findSummariesByUserId(@Param("userId") Long userId);

    /** 팀 상세 (3.2). myRole 을 채워야 하므로 userId 가 필요하다. */
    Optional<TeamResponse> findDetail(@Param("teamId") Long teamId,
                                      @Param("userId") Long userId);

    /** 팀 존재 확인용 (소프트 삭제 제외). 이름은 초대 수락 응답에도 쓴다. */
    Optional<Team> findById(@Param("teamId") Long teamId);

    void insert(Team team);   // useGeneratedKeys 로 id 채움

    /** null 인 필드는 건드리지 않는다 (PATCH). */
    int update(@Param("teamId") Long teamId,
               @Param("name") String name,
               @Param("description") String description);

    /** 초대 코드로 팀을 찾는다 (가입 신청 시). 소프트 삭제 제외. */
    Optional<Team> findByJoinCode(@Param("joinCode") String joinCode);

    /** 팀의 현재 초대 코드. 아직 발급 전이면 null. */
    String findJoinCode(@Param("teamId") Long teamId);

    /** 코드 생성 시 중복 회피용. join_code 는 UNIQUE 라 충돌하면 다시 뽑는다. */
    boolean existsByJoinCode(@Param("joinCode") String joinCode);

    int updateJoinCode(@Param("teamId") Long teamId, @Param("joinCode") String joinCode);

    /**
     * 팀 소프트 삭제 (3.16).
     *
     * <p><b>{@code join_code} 도 같이 비운다.</b> 코드는 UNIQUE 라 지운 팀이 붙들고 있으면
     * 그 문자열이 영영 재사용되지 않는다 — 조회는 이미 삭제된 팀을 거르므로 기능 차이는 없고,
     * 죽은 코드가 유니크 공간에 쌓이는 것만 막는다.
     */
    int softDelete(@Param("teamId") Long teamId);

    /**
     * 살아 있는 로봇 수. 팀 삭제를 막는 데 쓴다.
     *
     * <p>왜 막는가: 팀이 사라지면 그 로봇에 <b>접근할 경로가 없어진다</b>(로봇 권한이 팀 소속으로만
     * 판정된다). 로봇도 그 감지 이력도 아무도 못 보는 채로 남는다.
     */
    int countActiveRobots(@Param("teamId") Long teamId);
}
