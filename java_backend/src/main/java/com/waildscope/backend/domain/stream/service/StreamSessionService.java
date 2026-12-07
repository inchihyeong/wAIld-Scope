package com.waildscope.backend.domain.stream.service;

import com.waildscope.backend.domain.control.mqtt.RobotCommandPublisher;
import com.waildscope.backend.domain.robot.mapper.RobotMapper;
import com.waildscope.backend.domain.robot.vo.DeviceType;
import com.waildscope.backend.domain.robot.service.RobotAccessValidator;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.stream.dto.StreamSessionResponse;
import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper;
import com.waildscope.backend.domain.stream.vo.StreamSession;
import com.waildscope.backend.global.livekit.LiveKitRoom;
import com.waildscope.backend.global.livekit.LiveKitToken;
import com.waildscope.backend.global.livekit.LiveKitTokenService;
import com.waildscope.backend.global.support.AfterCommit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 영상 시청 세션. 정본은 docs/LIVEKIT_SYNC.md 3장.
 *
 * <p><b>이 서비스가 존재하는 이유는 시청자 수를 세기 위해서다.</b> 라파는 평소 LiveKit 에
 * 붙어 있지 않고 볼 사람이 생겼을 때만 접속한다 — 첫 시청자에 START, 마지막 시청자에 STOP 을
 * 보내려면 "지금 몇 명이 보고 있나"를 서버가 알아야 한다.
 *
 * <p>★ <b>조종은 2026-08-04 에 열렸다</b> ({@link #CAN_CONTROL}). 라파 워치독
 * ("stream_agent kill → 0.5초 정지")이 확인돼 B-3 이 풀렸다. 서버가 명령 경로에서
 * 빠지면서 <b>워치독이 유일한 안전장치</b>가 됐기 때문에 이게 전제 조건이었다.
 *
 * <p>★ <b>바깥으로 나가는 식별자는 전부 {@code deviceId} 다</b> (2026-08-04).
 * LiveKit 룸·identity 도, MQTT 토픽도 그 값이다 — <b>라파는 자기 {@code deviceId} 만 알고
 * AWS IoT 인증도 그 값으로 하기 때문</b>이다. {@code robotUid} 는 서버가 채번한 값이라
 * 장치가 모르므로 밖으로 내보내면 <b>아무도 안 듣는 곳으로 나간다.</b>
 *
 * <p>{@code robotUid} 는 <b>REST 경로에만</b> 남는다 — 사람이 화면에서 로봇을 가리키는 이름이다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StreamSessionService {

    /**
     * ★ <b>조종 허용 여부. 2026-08-04 에 열었다</b> (B-3 워치독 확인 완료).
     *
     * <p>이 값이 LiveKit 토큰의 {@code canPublishData} 가 되고, 그게 곧 조종 수단이다 —
     * {@code false} 면 프론트가 DataChannel 로 명령을 보낼 방법 자체가 없다.
     *
     * <p>⚠️ <b>시청자를 가리지 않는다.</b> 조종권 락이 구현돼 있지 않아
     * <b>동시에 보고 있는 사람 전원이 조종할 수 있다.</b> 두 명이 동시에 조작하면
     * 라파에는 두 사람의 명령이 번갈아 도착하고, 라파에는 누구 것을 들을지 고르는 로직이 없다.
     * 운영자가 여럿인 팀에서는 조종권 락(한 명만 {@code true})이 필요하다.
     */
    private static final boolean CAN_CONTROL = true;

    /** 정상 종료(사용자가 화면을 닫음). 좀비 정리와 구분해야 원인을 나중에 알 수 있다. */
    private static final String REASON_USER_END = "USER_END";
    /** LiveKit 이 퇴장을 알려준 경우. 대개 브라우저 강제 종료다. */
    private static final String REASON_PARTICIPANT_LEFT = "PARTICIPANT_LEFT";

    private final StreamSessionMapper sessionMapper;
    private final RobotMapper robotMapper;
    private final RobotAccessValidator accessValidator;
    private final LiveKitTokenService liveKitTokenService;
    private final RobotCommandPublisher commandPublisher;

    /**
     * 시청 시작 겸 갱신 (팀원). 시작과 keepalive 가 같은 동작이다.
     *
     * <p>나누지 않는 이유: keepalive 가 만료 뒤에 도착하면 세션은 이미 죽어 있고 라파도
     * STOP 을 받은 상태다. 그때 "세션 없음"으로 거절하면 프론트가 시작 경로를 따로 타야 하는데,
     * 되살리는 것과 새로 시작하는 것의 <b>결과가 완전히 같다.</b>
     *
     * <p><b>MQTT START 는 세션을 넣은 뒤에 보낸다.</b> 순서가 반대면 라파가 붙었는데
     * DB 저장이 실패해 <b>아무도 안 보는 상태로 송출이 남는다.</b>
     *
     * <p>동시에 두 명이 들어오면 둘 다 "첫 시청자"로 판정해 START 를 두 번 보낼 수 있다.
     * 락을 걸지 않는다 — 라파가 START 를 멱등하게 처리하므로 중복은 무해하고,
     * 반대로 <b>놓치면 영상이 영영 안 나온다.</b>
     */
    @Transactional
    public StreamSessionResponse startOrRenew(String robotUid, Long userId) {
        Robot robot = accessValidator.requireMember(robotUid, userId);

        boolean firstViewer = sessionMapper.countAlive(robot.getId()) == 0;
        sessionMapper.startOrRenew(StreamSession.builder()
                .robotId(robot.getId())
                .userId(userId)
                .build());

        if (firstViewer) {
            // ★ 커밋 뒤에 보낸다. 트랜잭션 안에서 발행하면 브로커가 죽어 있을 때
            //   DB 커넥션을 쥔 채 수 초를 기다려 풀이 마르고, MQTT 와 무관한 API 까지 멈춘다.
            AfterCommit.run(() -> wakeRobot(robot.getDeviceId()));
        }

        // 룸 이름은 deviceId 다 (2026-08-04). robotUid 를 넘기면 라파와 다른 방에 들어가
        // 에러 없이 "영상이 안 나온다" 로만 보인다.
        LiveKitToken token =
                liveKitTokenService.issueViewerToken(robot.getDeviceId(), userId, CAN_CONTROL);
        return toResponse(token, sessionMapper.countAlive(robot.getId()));
    }

    /**
     * 라파를 깨운다 — <b>입장권을 함께 보낸다</b> (2026-08-03 변경).
     *
     * <p>예전엔 라파가 {@code POST /internal/v1/devices/{deviceId}/{type}/token} 을 직접 불러
     * 토큰을 받아 갔는데, <b>계약서에 우리 서버 주소가 없어서 라파가 부를 대상이 없었다.</b>
     * 라파가 MQTT 하나만 알면 되도록 바꿨다.
     *
     * <p>토큰 TTL(기본 1시간)이 시청 시간보다 짧을 수 있으므로
     * {@code StreamTokenRefresher} 가 살아 있는 세션에 주기적으로 새 START 를 밀어 준다.
     */
    void wakeRobot(String deviceId) {
        // 룸·identity·MQTT 토픽이 전부 deviceId 하나로 통일됐다 (2026-08-04).
        // 라파는 자기 deviceId 만 알고 IoT 인증도 그 값으로 하므로, robotUid 로 쏘면
        // 아무도 구독하지 않는 토픽에 발행돼 로그엔 성공이 찍히고 로봇은 반응하지 않는다.
        LiveKitToken deviceToken = liveKitTokenService.issueDeviceToken(deviceId, DeviceType.PI);
        commandPublisher.publishStreamStart(deviceId, deviceToken);
    }

    /**
     * 시청 종료 (팀원). <b>멱등하다</b> — 이미 끝난 세션에 다시 불러도 200 이다.
     * 브라우저가 종료 직전에 두 번 보내는 건 정상 동작이고, 두 번째에 에러를 띄우면
     * 사용자는 첫 번째도 실패한 줄 안다.
     *
     * <p><b>마지막 시청자면 라파를 재운다.</b> 세션을 닫은 뒤에 세므로, 방금 나간 본인은
     * 이미 빠진 상태에서 판정된다.
     */
    @Transactional
    public void end(String robotUid, Long userId) {
        Robot robot = accessValidator.requireMember(robotUid, userId);

        sessionMapper.end(robot.getId(), userId, REASON_USER_END);
        stopIfNobodyWatching(robot.getId(), robot.getDeviceId());
    }

    /**
     * LiveKit 이 알려준 퇴장 처리 (webhook {@code participant_left}).
     *
     * <p><b>브라우저를 강제 종료하면 {@code DELETE} 가 오지 않는다.</b> 스케줄러도 결국 치우지만
     * keepalive 만료(60초) + 주기(30초)를 기다려야 해서 최대 90초간 로봇이 헛되이 송출한다.
     * webhook 은 그걸 <b>몇 초로 줄인다.</b>
     *
     * <p>스케줄러를 대체하지는 않는다 — webhook 은 네트워크로 오는 신호라 유실되거나
     * 서버 재시작 중에 놓칠 수 있다. 둘 다 있어야 한다.
     *
     * <p>권한 검증을 하지 않는다. 호출자가 사용자가 아니라 LiveKit 이고,
     * <b>요청의 진위는 서명으로 이미 확인됐다.</b> 대신 identity 로 특정된 세션 하나만 닫는다.
     *
     * @param room     LiveKit 룸 이름 = {@code deviceId} (예 {@code JIRI-CAM-01})
     * @param identity 룸에는 장치({@code JIRI-CAM-01-drive})도 있다. 사용자가 아니면 아무 일도 하지 않는다
     */
    @Transactional
    public void endByParticipant(String room, String identity) {
        Long userId = LiveKitRoom.userIdOf(identity);
        if (userId == null) {
            return;
        }
        // ★ 룸 이름이 deviceId 다 (2026-08-04). findByUid 로 찾으면 항상 비어서
        //   세션이 안 닫히고 STOP 이 안 나간다 - 아무도 안 보는데 라파가 계속 송출한다.
        //   webhook 은 실패해도 200 을 주므로 로그 말고는 증상이 없다.
        Robot robot = robotMapper.findByDeviceId(room).orElse(null);
        if (robot == null) {
            // 삭제된 로봇의 룸이 뒤늦게 정리되는 경우다. 남길 세션도 없다.
            log.debug("webhook 이 가리키는 로봇이 없다: room={}", room);
            return;
        }

        sessionMapper.end(robot.getId(), userId, REASON_PARTICIPANT_LEFT);
        stopIfNobodyWatching(robot.getId(), robot.getDeviceId());
    }

    /**
     * 시청자가 아무도 없으면 STOP 을 보낸다.
     *
     * <p>세션이 이미 닫혀 있었어도(멱등 호출) 확인한다 — 다른 경로로 마지막 사람이 빠졌는데
     * STOP 이 유실됐을 수 있고, <b>중복 STOP 은 무해하지만 누락은 배터리와 요금으로 이어진다.</b>
     */
    void stopIfNobodyWatching(Long robotId, String deviceId) {
        if (sessionMapper.countAlive(robotId) == 0) {
            // START 와 같은 이유로 커밋 뒤에 보낸다. 좀비 정리 스케줄러도 이 경로를 타는데,
            // 거기서 막히면 스케줄러 스레드가 통째로 잡혀 다음 정리가 아예 안 돈다.
            AfterCommit.run(() -> commandPublisher.publishStreamStop(deviceId));
        }
    }

    private StreamSessionResponse toResponse(LiveKitToken token, int viewerCount) {
        return new StreamSessionResponse(
                token.token(),
                token.wsUrl(),
                token.room(),
                token.identity(),
                CAN_CONTROL,
                viewerCount,
                token.expiresAt());
    }
}
