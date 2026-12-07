package com.waildscope.backend.domain.control.mapper;

import com.waildscope.backend.domain.control.vo.ActiveSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Optional;

@Mapper
public interface ControlSessionMapper {

    /**
     * 살아 있는 세션 조회. <b>ACTIVE 인 것만으로는 부족하다</b> —
     * 앱이 죽어도 행은 ACTIVE 로 남으므로 last_ping_at 이 10초 안쪽인지 함께 본다.
     */
    Optional<ActiveSession> findLiveByRobotId(@Param("robotId") Long robotId);

    /** 강제 회수 (7.4). ACTIVE 인 세션을 FORCED 로 닫는다. */
    int forceRelease(@Param("sessionId") Long sessionId);
}
