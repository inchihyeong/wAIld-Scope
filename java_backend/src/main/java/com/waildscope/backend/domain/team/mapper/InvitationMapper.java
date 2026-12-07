package com.waildscope.backend.domain.team.mapper;

import com.waildscope.backend.domain.team.dto.MyInvitationResponse;
import com.waildscope.backend.domain.team.dto.TeamInvitationResponse;
import com.waildscope.backend.domain.team.vo.Invitation;
import com.waildscope.backend.domain.team.vo.InvitationStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface InvitationMapper {

    /** 내가 받은 초대 (2.2). 만료·응답 완료 건은 제외한다. */
    List<MyInvitationResponse> findPendingByEmail(@Param("email") String email);

    /** 팀의 대기 중인 초대 (3.5). */
    List<TeamInvitationResponse> findPendingByTeamId(@Param("teamId") Long teamId);

    Optional<Invitation> findById(@Param("id") Long id);

    /** 중복 초대 방지 (3.6). DB 유니크(uk_inv_pending)도 있지만 409 를 주려면 미리 본다. */
    boolean existsPending(@Param("teamId") Long teamId, @Param("email") String email);

    /** pending_email 은 generated column 이라 INSERT 에 넣지 않는다. */
    void insert(Invitation invitation);

    /** 행은 지우지 않고 상태만 바꾼다(이력 보존). */
    int updateStatus(@Param("id") Long id,
                     @Param("status") InvitationStatus status,
                     @Param("respondedAt") LocalDateTime respondedAt);
}
