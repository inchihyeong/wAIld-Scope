package com.waildscope.backend.domain.team.mapper;

import com.waildscope.backend.domain.team.dto.MyJoinRequestResponse;
import com.waildscope.backend.domain.team.dto.TeamJoinRequestResponse;
import com.waildscope.backend.domain.team.vo.JoinRequestStatus;
import com.waildscope.backend.domain.team.vo.TeamJoinRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Mapper
public interface TeamJoinRequestMapper {

    /** 내가 보낸 가입 신청 (대기 중). 승인/거절/취소된 건은 제외한다. */
    List<MyJoinRequestResponse> findPendingByUserId(@Param("userId") Long userId);

    /** 팀의 대기 중인 가입 신청. 관리자 승인 화면에서 쓴다. */
    List<TeamJoinRequestResponse> findPendingByTeamId(@Param("teamId") Long teamId);

    Optional<TeamJoinRequest> findById(@Param("id") Long id);

    /** 중복 신청 방지. DB 유니크(uk_jr_pending)도 있지만 409 를 주려면 미리 본다. */
    boolean existsPending(@Param("teamId") Long teamId, @Param("userId") Long userId);

    /** pending_user_id 는 generated column 이라 INSERT 에 넣지 않는다. */
    void insert(TeamJoinRequest request);

    /** 행은 지우지 않고 상태만 바꾼다(이력 보존). PENDING 일 때만 바뀌어 이중 처리를 막는다. */
    int updateStatus(@Param("id") Long id,
                     @Param("status") JoinRequestStatus status,
                     @Param("respondedBy") Long respondedBy,
                     @Param("respondedAt") LocalDateTime respondedAt);
}
