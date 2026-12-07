package com.waildscope.backend.global.livekit;

import com.waildscope.backend.domain.robot.vo.DeviceType;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import io.livekit.server.AccessToken;
import io.livekit.server.CanPublish;
import io.livekit.server.CanPublishData;
import io.livekit.server.CanSubscribe;
import io.livekit.server.RoomJoin;
import io.livekit.server.RoomName;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * LiveKit 입장 토큰 발급. 정본은 docs/LIVEKIT_SYNC.md 4장.
 *
 * <p><b>서버는 조종 명령 경로에 없다.</b> 누가 무엇을 할 수 있는지만 토큰에 새겨 주고,
 * 실제 데이터는 프론트 ↔ 라파가 직접 주고받는다.
 *
 * <p><b>토큰 발급은 네트워크를 쓰지 않는다.</b> API 시크릿으로 JWT 에 서명할 뿐이라
 * LiveKit 서버에 붙지 않는다 — 발급이 성공했다고 룸이 살아 있다는 뜻은 아니다.
 */
@Slf4j
@Service
public class LiveKitTokenService {

    private final AppProperties.LiveKit props;
    private final boolean configured;

    public LiveKitTokenService(AppProperties props) {
        this.props = props.livekit();
        this.configured = isNotBlank(this.props.apiKey())
                && isNotBlank(this.props.apiSecret())
                && isNotBlank(this.props.wsUrl());

        // 기동은 막지 않는다. LiveKit 을 아직 안 띄운 상태에서도 나머지 API 는 돌아야 한다.
        // 대신 실제로 부르면 아래에서 분명한 메시지로 막힌다.
        if (!configured) {
            log.warn("LiveKit 설정이 비어 있다 (LIVEKIT_API_KEY/SECRET/WS_URL). 토큰 발급이 막힌다.");
        }
    }

    /**
     * 라파·젯슨용 장치 토큰.
     *
     * <p><b>{@code canSubscribe=false} 가 핵심이다.</b> 장치는 남의 영상을 볼 이유가 없고,
     * 이렇게 두면 <b>장치 API 키가 새어도 영상이 유출되지 않는다.</b>
     *
     * <p>{@code canPublishData=true} 인 이유는 텔레메트리(배터리·GPS)를 DataChannel 로
     * 프론트에 직접 보내기 때문이다 (LIVEKIT_SYNC.md 7장).
     */
    public LiveKitToken issueDeviceToken(String deviceId, DeviceType deviceType) {
        return issue(
                LiveKitRoom.of(deviceId),
                deviceType.identityOf(deviceId),
                Duration.ofSeconds(props.deviceTokenTtlSeconds()),
                true,   // canPublish   — 영상 발행
                false,  // canSubscribe — 남의 영상은 안 본다
                true);  // canPublishData — 텔레메트리
    }

    /**
     * 사용자용 시청 토큰.
     *
     * @param canControl 조종권 보유 여부. <b>이 값이 곧 조종 락이다</b> —
     *                   {@code false} 면 명령을 보낼 수단 자체가 없다.
     *                   <b>단 이미 발급된 토큰은 회수되지 않는다.</b> 조종권을 뺏을 때는
     *                   {@code RoomServiceClient.updateParticipant} 로 실시간 강등해야 한다
     *                   (LIVEKIT_SYNC.md 4.3).
     */
    public LiveKitToken issueViewerToken(String deviceId, Long userId, boolean canControl) {
        return issue(
                LiveKitRoom.of(deviceId),
                LiveKitRoom.userIdentity(userId),
                Duration.ofSeconds(props.viewerTokenTtlSeconds()),
                false,       // canPublish — 사용자는 영상을 올리지 않는다
                true,        // canSubscribe
                canControl); // canPublishData — 조종 락
    }

    private LiveKitToken issue(String room, String identity, Duration ttl,
                               boolean canPublish, boolean canSubscribe, boolean canPublishData) {
        if (!configured) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "LiveKit 설정이 없습니다. LIVEKIT_API_KEY / LIVEKIT_API_SECRET / LIVEKIT_WS_URL 을 확인해 주세요.");
        }

        AccessToken token = new AccessToken(props.apiKey(), props.apiSecret());
        token.setIdentity(identity);
        // SDK 의 ttl 단위는 밀리초다. 초를 그대로 넣으면 몇 초 만에 만료된다
        // (LiveKitTokenServiceTest 가 실제 만료 시각을 디코딩해 이걸 지킨다).
        token.setTtl(ttl.toMillis());
        token.addGrants(
                new RoomJoin(true),
                new RoomName(room),
                new CanPublish(canPublish),
                new CanSubscribe(canSubscribe),
                new CanPublishData(canPublishData));

        return new LiveKitToken(
                token.toJwt(),
                props.wsUrl(),
                room,
                identity,
                LocalDateTime.now(ZoneOffset.UTC).plus(ttl).truncatedTo(ChronoUnit.SECONDS));
    }

    private static boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
