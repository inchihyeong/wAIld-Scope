package com.waildscope.backend.domain.stream.mapper;

import com.waildscope.backend.domain.stream.vo.StreamSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface StreamSessionMapper {

    /**
     * 살아 있는 시청자 수. <b>START/STOP 판정의 유일한 근거다.</b>
     * 이 값이 0→1 이면 라파를 깨우고, 1→0 이면 재운다.
     */
    int countAlive(@Param("robotId") Long robotId);

    /**
     * 시청 시작 겸 갱신. <b>같은 사용자는 항상 재획득한다</b> —
     * 탭을 새로 열거나 네트워크가 순단됐을 때 거절하면 영상이 영영 안 붙는다.
     * {@code uk_stream_active} 가 막는 자리를 upsert 로 되살린다.
     *
     * <p>⚠️ {@code active_user_id} 는 generated column 이라 INSERT·UPDATE 에 넣지 않는다.
     */
    void startOrRenew(StreamSession session);

    /** 정상 종료. 살아 있는 세션만 닫는다. */
    int end(@Param("robotId") Long robotId,
            @Param("userId") Long userId,
            @Param("endReason") String endReason);

    /**
     * keepalive 가 끊긴 세션이 있는 로봇. <b>이게 없으면 브라우저를 강제 종료했을 때
     * 행이 영영 살아 있는 것으로 보여 라파가 계속 송출한다</b> — 배터리와 요금이 그대로 나간다.
     *
     * <p>{@code robotUid} 를 같이 가져오는 이유는 MQTT 토픽 이름이 그 값이기 때문이다.
     * 로봇 조회를 한 번 더 하지 않는다.
     *
     * @return 정리 대상이 있는 로봇들. 호출자가 닫은 뒤 시청자 0 이면 STOP 을 보낸다
     */
    List<StaleRobot> findStaleRobots();

    /**
     * <b>지금 실제로 보고 있는 사람이 있는</b> 로봇.
     *
     * <p>START 에 실어 보낸 LiveKit 입장권이 만료되기 전에 새로 밀어 주려면
     * "어느 로봇이 아직 송출 중인가"를 알아야 한다 ({@code StreamTokenRefresher}).
     * {@code findStaleRobots} 와 반대 조건이다 — 저쪽은 죽은 세션, 여기는 산 세션이다.
     */
    List<StaleRobot> findActiveRobots();

    /**
     * 세션이 걸린 로봇.
     *
     * @param robotUid MQTT 토픽 이름({@code robot/{robotUid}/stream})
     * @param deviceId LiveKit 룸 이름. <b>둘 다 필요하다</b> — 입장권은 {@code deviceId} 로
     *                 만들고 발행은 {@code robotUid} 토픽으로 한다 (2026-08-04)
     */
    record StaleRobot(Long robotId, String robotUid, String deviceId) {}

    int endStale(@Param("endReason") String endReason);
}
