package com.waildscope.backend.global.livekit;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

/**
 * LiveKit 룸·참가자 이름 규칙. 정본은 docs/LIVEKIT_SYNC.md 2장.
 *
 * <p><b>세 팀이 같이 쓰는 문자열이라 여기 한 곳에서만 만든다.</b>
 * 프론트가 이 규칙으로 트랙을 구분하고 라파가 자기 identity 로 입장한다 —
 * 값이 어긋나면 영상이 붙지 않는데 에러는 안 난다.
 *
 * <p>★ <b>룸 이름은 {@code deviceId} 다</b> (2026-08-04, {@code robotUid} 에서 변경).
 * 사용자 identity 만 {@code user-} 접두사를 쓴다.
 */
public final class LiveKitRoom {

    private static final String USER_PREFIX = "user-";

    private LiveKitRoom() {
    }

    /**
     * 룸 이름은 {@code deviceId} 그대로다. 예: {@code JIRI-CAM-01}.
     *
     * <p>★ <b>2026-08-04 에 {@code robotUid} 에서 바뀌었다.</b> 라파·젯슨은 자기
     * {@code deviceId} 를 설정파일로 들고 있지만 {@code robotUid} 는 서버가 채번한 값이라
     * 모른다. 룸을 {@code deviceId} 로 두면 장치가 <b>서버에 묻지 않고도 자기 방을 안다.</b>
     *
     * <p>★ <b>접두사를 덧붙이지 않는다.</b> 라파·프론트가 쓰는 이름과 한 글자라도 어긋나면
     * <b>같은 로봇인데 서로 다른 방에 들어가고</b>, 에러 없이 "영상이 안 나온다" 로만 보인다.
     *
     * <p><b>로봇당 하나다. 팀 단위로 묶지 않는다</b> — 팀으로 묶으면 로봇이 여럿일 때
     * 트랙 구분이 안 되고 조종권이 성립하지 않는다.
     *
     * <p>⚠️ <b>{@code deviceId} 는 {@code robotUid} 와 달리 비어 있을 수 있다</b>(컬럼이 nullable).
     * 빈 값으로 룸을 만들면 모든 로봇이 <b>같은 방("")에 들어가</b> 남의 영상이 섞인다.
     * 그래서 여기서 끊는다 — 등록·수정에서 이미 막지만 마지막 방어선을 둔다.
     */
    public static String of(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new BusinessException(ErrorCode.DEVICE_NOT_FOUND,
                    "이 로봇에는 장치 ID 가 없어 영상 룸을 만들 수 없습니다. 로봇 수정에서 deviceId 를 등록해 주세요.");
        }
        return deviceId;
    }

    /** {@code user-7}. 시청자 identity. */
    public static String userIdentity(Long userId) {
        return USER_PREFIX + userId;
    }

    /**
     * {@code user-7} → {@code 7}. 사용자 identity 가 아니면 {@code null}.
     *
     * <p>webhook 이 알려주는 건 identity 문자열뿐이라 여기서 되돌린다.
     * 룸에는 장치({@code robot-001-drive})도 같이 들어와 있으므로
     * <b>사용자가 아닌 참가자는 걸러내야 한다</b> — 라파가 잠깐 끊겼다고
     * 남의 시청 세션을 닫으면 안 된다.
     */
    public static Long userIdOf(String identity) {
        if (identity == null || !identity.startsWith(USER_PREFIX)) {
            return null;
        }
        try {
            return Long.valueOf(identity.substring(USER_PREFIX.length()));
        } catch (NumberFormatException e) {
            // 규칙에 없는 identity 다. 무시하는 게 맞다 — 예외를 던지면 webhook 이 재시도로 쌓인다.
            return null;
        }
    }
}
