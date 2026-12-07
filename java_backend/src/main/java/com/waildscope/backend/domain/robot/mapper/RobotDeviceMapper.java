package com.waildscope.backend.domain.robot.mapper;

import com.waildscope.backend.domain.robot.vo.RobotDevice;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface RobotDeviceMapper {

    /** 이 로봇에 붙었던 장치들. 행이 있다는 건 한 번이라도 토큰을 받아 갔다는 뜻이다. */
    List<RobotDevice> findByRobotId(@Param("robotId") Long robotId);

    /**
     * 접속 기록. 처음이면 행을 만들고, 있으면 {@code last_seen_at} 만 갱신한다.
     *
     * <p>장치 등록이라는 별도 절차를 두지 않기로 해서(2026-07-31) 여기가 유일한 생성 지점이다.
     * {@code uk_robot_device} 가 로봇당 타입별 1행을 강제하므로 upsert 로 충분하다.
     *
     * <p><b>{@code last_seen_at} 이 장치별 온라인 판정의 유일한 근거다.</b>
     * 로봇은 서버에 다른 요청을 하지 않는다.
     */
    void upsertLastSeen(RobotDevice device);
}
