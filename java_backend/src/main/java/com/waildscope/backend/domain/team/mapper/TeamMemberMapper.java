package com.waildscope.backend.domain.team.mapper;

import com.waildscope.backend.domain.team.dto.TeamMemberResponse;
import com.waildscope.backend.domain.team.vo.TeamMember;
import com.waildscope.backend.domain.team.vo.TeamRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface TeamMemberMapper {

    /**
     * 이 유저의 팀 내 롤. 비어 있으면 소속이 아니다.
     * <b>모든 팀 API 의 관문</b>이라 가장 자주 불린다.
     */
    Optional<TeamRole> findRole(@Param("teamId") Long teamId,
                                @Param("userId") Long userId);

    /** 팀원 목록 (3.4). isMe 를 채우려면 조회자 id 가 필요하다. */
    List<TeamMemberResponse> findByTeamId(@Param("teamId") Long teamId,
                                          @Param("currentUserId") Long currentUserId);

    /**
     * 이 이메일의 유저가 이미 팀원인가 (초대 시 ALREADY_MEMBER 판정).
     * `users.email` 이 UNIQUE 가 아니라 id 로 먼저 찾지 않고 EXISTS 로 한 번에 본다 (TODO.md D-3).
     */
    boolean existsMemberByEmail(@Param("teamId") Long teamId, @Param("email") String email);

    void insert(TeamMember member);

    int updateRole(@Param("teamId") Long teamId,
                   @Param("userId") Long userId,
                   @Param("role") TeamRole role);

    int delete(@Param("teamId") Long teamId, @Param("userId") Long userId);
}
