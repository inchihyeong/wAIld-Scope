package com.waildscope.backend.domain.robot.mapper;

import com.waildscope.backend.domain.robot.dto.RobotDetailResponse;
import com.waildscope.backend.domain.robot.dto.RobotSummaryResponse;
import com.waildscope.backend.domain.robot.vo.Robot;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface RobotMapper {

    /** 팀의 로봇 목록 (4.1). 점유 정보를 control_sessions 에서 함께 채운다. */
    List<RobotSummaryResponse> findSummariesByTeamId(@Param("teamId") Long teamId,
                                                     @Param("userId") Long userId);

    /** 로봇 상세 (4.2). 소속 검증은 서비스가 별도로 한다. */
    Optional<RobotDetailResponse> findDetailByUid(@Param("robotUid") String robotUid,
                                                  @Param("userId") Long userId);

    /** 권한 검증·내부 조회용. 삭제된 로봇은 없는 것으로 본다. */
    Optional<Robot> findByUid(@Param("robotUid") String robotUid);

    /**
     * 엣지 장치 ID 로 로봇 찾기. 장치가 LiveKit 토큰을 받아 갈 때 쓴다
     * (docs/LIVEKIT_SYNC.md 4.1).
     *
     * <p>감지 수신의 {@code findRobotRefByDeviceId} 와 같은 컬럼을 보지만 그쪽은
     * 팀 집계에 쓸 최소 필드만 가져온다. 여기는 {@code robotUid}(= LiveKit 룸 이름)가 필요하다.
     */
    Optional<Robot> findByDeviceId(@Param("deviceId") String deviceId);

    /**
     * 이 팀에서 다음에 쓸 robotUid 순번.
     * <p>동시 등록이 겹치면 같은 번호가 나올 수 있으나 {@code uk_robots_uid} 가 막는다.
     * 서비스가 중복을 잡아 재시도한다 — 조회+INSERT 를 트랜잭션으로 묶어 직렬화하는 것보다
     * 충돌이 드문 쪽에 비용을 두는 편이 낫다.
     */
    int findNextUidSequence();

    void insert(Robot robot);

    /**
     * 표시명·엣지 장치 ID 수정.
     *
     * <p>{@code deviceId} 가 {@code null} 이면 기존 값을 유지한다 — "안 보냄"과 "비우기"를
     * 구분하지 않으면 이름만 바꾸려는 요청이 장치 연결을 끊어 버린다.
     * 비우려면 빈 문자열을 보낸다(매퍼가 NULL 로 바꿔 넣는다).
     */
    int update(@Param("robotUid") String robotUid,
               @Param("name") String name,
               @Param("deviceId") String deviceId);

    /** 소프트 삭제. 감지 이력은 남는다. */
    int softDelete(@Param("robotUid") String robotUid);
}
