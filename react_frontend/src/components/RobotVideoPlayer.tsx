import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Room,
  RoomEvent,
  RemoteParticipant,
  RemoteTrack,
  RemoteTrackPublication,
  Track,
} from 'livekit-client';
import {
  startStreamSession,
  keepaliveStreamSession,
  endStreamSession,
} from '../api/robot';
import './RobotVideoPlayer.css';

type PlayerState = 'idle' | 'connecting' | 'waiting' | 'live' | 'error';

interface RobotVideoPlayerProps {
  robotUid: string;
  robotName: string;
}

// API_SPEC 4.7 세션 수명 — keepalive 주기(30초)와 토큰 TTL은 다른 값이다.
const KEEPALIVE_INTERVAL_MS = 30_000;

// 조종 명령 발행 주기. FRONTEND_HANDOFF.md(임베 팀, 테스트 완료) 권장 5~10Hz 중 상단값.
const DRIVE_PUBLISH_INTERVAL_MS = 100;

const DRIVE_KEYS = ['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'] as const;
type DriveKey = (typeof DRIVE_KEYS)[number];

function isDriveKey(key: string): key is DriveKey {
  return (DRIVE_KEYS as readonly string[]).includes(key);
}

// 상/하 = 전진/후진(throttle), 좌/우 = 회전(steer) — 서로 다른 키라 동시에 눌리면
// 대각(예: 전진+좌회전)도 그대로 나간다(임베 팀 확정 표: 9가지 조합, 대각 4건 포함).
// steer는 -1이 좌회전 / +1이 우회전, throttle은 +1이 전진 / -1이 후진 —
// embedded_device/motor.py가 받는 부호와 그대로 일치하므로 임베디드 쪽에서 더 이상
// 부호를 뒤집지 않아도 된다(예전 {linear, angular} 계약에서 넘어옴 — angular는 +가
// 좌회전이라 steer와 부호가 반대였다).
function computeDrive(pressed: ReadonlySet<DriveKey>): { throttle: number; steer: number } {
  const throttle = (pressed.has('ArrowUp') ? 1 : 0) + (pressed.has('ArrowDown') ? -1 : 0);
  const steer = (pressed.has('ArrowRight') ? 1 : 0) + (pressed.has('ArrowLeft') ? -1 : 0);
  return { throttle, steer };
}

// 라파는 첫 시청자가 붙을 때만 서버가 깨운다(2~5초 소요) — 토큰을 받자마자 영상이
// 나온다고 가정하면 안 된다. participant_connected("{robotUid}-drive")를 기다렸다가
// 그 참가자의 비디오 트랙만 구독한다(4.7 ★ 프론트 필수 규칙 1).
function RobotVideoPlayer({ robotUid, robotName }: RobotVideoPlayerProps) {
  const videoRef = useRef<HTMLVideoElement>(null);
  const containerRef = useRef<HTMLDivElement>(null);
  const roomRef = useRef<Room | null>(null);
  const [state, setState] = useState<PlayerState>('idle');
  const [started, setStarted] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [viewerCount, setViewerCount] = useState<number | null>(null);
  const [isFullscreen, setIsFullscreen] = useState(false);

  // canControl은 세션 응답이 주는 조종권 여부 — 워치독이 확인되기 전까지는 서버가
  // 항상 false를 준다(안전장치). controlActive는 사용자가 "조종" 버튼을 누른 상태다.
  const [canControl, setCanControl] = useState(false);
  const [controlActive, setControlActive] = useState(false);
  const [pressedKeys, setPressedKeys] = useState<ReadonlySet<DriveKey>>(new Set());
  // 실제 눌림 상태의 단일 소스 — 발행 타이머가 매 tick 여기서 읽는다. pressedKeys(state)는
  // 화면 표시용 스냅샷일 뿐이라 항상 이 ref와 함께 갱신한다. 키보드(물리 키)와 D패드
  // 터치/클릭이 이 셋을 공유해야 동시에 눌러도(대각 이동) 하나의 상태로 합쳐진다.
  const pressedRef = useRef<Set<DriveKey>>(new Set());

  const pressKey = useCallback((key: DriveKey) => {
    if (pressedRef.current.has(key)) return;
    pressedRef.current.add(key);
    setPressedKeys(new Set(pressedRef.current));
  }, []);

  const releaseKey = useCallback((key: DriveKey) => {
    if (!pressedRef.current.has(key)) return;
    pressedRef.current.delete(key);
    setPressedKeys(new Set(pressedRef.current));
  }, []);

  const releaseAllKeys = useCallback(() => {
    if (pressedRef.current.size === 0) return;
    pressedRef.current.clear();
    setPressedKeys(new Set());
  }, []);

  // 자율주행 기본값은 수동조종 — 로봇은 이 버튼을 눌러야 자율주행을 시작한다.
  // 이 값은 "마지막으로 내가 보낸 목표 모드"일 뿐이다. 자율주행 중 방향키를 누르면
  // 로봇이 알아서 수동으로 넘어갔다가 2.5초 뒤 다시 자율로 복귀하는데(임베디드팀
  // AUTO_MODE_FRONTEND.md 확정 계약), 그 과정에서 프론트가 상태를 다시 맞출 필요는
  // 없다 — 그 계약이 의도한 대로다.
  const [autoMode, setAutoMode] = useState(false);

  useEffect(() => {
    // '라이브 영상 보기'를 누르기 전에는 신호를 쏘지 않는다 — 페이지 진입만으로
    // startStreamSession을 호출하지 않도록 여기서 막는다.
    if (!started) return;

    let cancelled = false;
    let keepaliveTimer: ReturnType<typeof setInterval> | null = null;
    const room = new Room();
    roomRef.current = room;
    // room(=식별자)은 백엔드가 응답으로 주는 값을 써야 한다 — robotUid를 그대로 방
    // 이름에 쓴다고 가정하면 안 된다(임베 팀 지적). startStreamSession 응답이 오기
    // 전까지는 빈 문자열이라 어떤 참가자와도 매치되지 않는다.
    let driveIdentity = '';

    setState('connecting');
    setError(null);
    setViewerCount(null);
    setCanControl(false);
    setAutoMode(false); // 새 세션은 항상 수동조종 기본값에서 시작

    // TEMP-DEBUG: 라이브킷 송출 테스트용 임시 로그. 원인 확인되면 지울 것.
    const subscribeIfDrive = (participant: RemoteParticipant) => {
      console.debug('[LiveKit] 참가자 확인:', participant.identity, '(기대값:', driveIdentity, ')');
      if (participant.identity !== driveIdentity) return;
      participant.videoTrackPublications.forEach((pub) => {
        console.debug('[LiveKit] drive 참가자의 트랙:', pub.kind, 'subscribed=', pub.isSubscribed);
        pub.setSubscribed(true);
      });
    };

    room.on(RoomEvent.ParticipantConnected, subscribeIfDrive);
    room.on(RoomEvent.TrackPublished, (_pub: RemoteTrackPublication, participant: RemoteParticipant) =>
      subscribeIfDrive(participant)
    );
    room.on(
      RoomEvent.TrackSubscribed,
      (track: RemoteTrack, _pub: RemoteTrackPublication, participant: RemoteParticipant) => {
        console.debug('[LiveKit] TrackSubscribed:', participant.identity, track.kind);
        if (participant.identity !== driveIdentity || track.kind !== Track.Kind.Video) return;
        if (videoRef.current) track.attach(videoRef.current);
        setState('live');
      }
    );
    room.on(RoomEvent.ParticipantDisconnected, (participant: RemoteParticipant) => {
      console.debug('[LiveKit] ParticipantDisconnected:', participant.identity);
      if (participant.identity === driveIdentity) setState('waiting');
    });
    room.on(RoomEvent.Disconnected, (reason) => {
      console.debug('[LiveKit] Disconnected, reason=', reason);
      if (!cancelled) {
        setState('error');
        setCanControl(false);
        setAutoMode(false); // 연결이 끊기면 다음 세션도 수동조종 기본값에서 다시 시작
      }
    });

    startStreamSession(robotUid)
      .then((session) => {
        if (cancelled) return null;
        driveIdentity = `${session.room}-drive`;
        setViewerCount(session.viewerCount);
        setCanControl(session.canControl);
        return room.connect(session.wsUrl, session.token, { autoSubscribe: false });
      })
      .then(() => {
        if (cancelled) return;
        // TEMP-DEBUG
        console.debug(
          '[LiveKit] connect 완료. room.remoteParticipants 크기=',
          room.remoteParticipants.size,
          Array.from(room.remoteParticipants.keys())
        );
        // 우리가 붙기 전부터 라파가 이미 방에 있었을 수 있다 — 이벤트를 기다리지 않고 한 번 훑는다.
        room.remoteParticipants.forEach(subscribeIfDrive);
        setState((current) => (current === 'connecting' ? 'waiting' : current));

        keepaliveTimer = setInterval(() => {
          keepaliveStreamSession(robotUid)
            .then((session) => {
              if (!cancelled) {
                setViewerCount(session.viewerCount);
                setCanControl(session.canControl);
              }
            })
            .catch(() => {});
        }, KEEPALIVE_INTERVAL_MS);
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        setError(err instanceof Error ? err.message : '영상 연결에 실패했습니다.');
        setState('error');
      });

    return () => {
      cancelled = true;
      if (keepaliveTimer) clearInterval(keepaliveTimer);
      room.removeAllListeners();
      room.disconnect();
      roomRef.current = null;
      // 탭이 살아있는 동안의 정상 정리 경로. 강제 종료(브라우저 크래시 등)는
      // beforeunload 이펙트가 최선 노력으로 커버하고, 그마저 실패해도 서버 좀비
      // 정리 스케줄러(60초)가 뒤처리한다(4.7 ★ 규칙 3).
      endStreamSession(robotUid).catch(() => {});
    };
  }, [robotUid, started]);

  // 브라우저 강제 종료·새로고침 시에도 세션 종료를 시도한다(위 cleanup과 별도 경로).
  // started가 false면(아직 연결한 적 없음) 세션 자체가 없으니 호출하지 않는다.
  useEffect(() => {
    if (!started) return;
    const handleBeforeUnload = () => {
      endStreamSession(robotUid).catch(() => {});
    };
    window.addEventListener('beforeunload', handleBeforeUnload);
    return () => window.removeEventListener('beforeunload', handleBeforeUnload);
  }, [robotUid, started]);

  useEffect(() => {
    const handleChange = () => setIsFullscreen(document.fullscreenElement === containerRef.current);
    document.addEventListener('fullscreenchange', handleChange);
    return () => document.removeEventListener('fullscreenchange', handleChange);
  }, []);

  // 조종은 "조종 전체화면" 안에서만 의미가 있다 — 전체화면을 나가거나, 조종권이
  // 회수되거나, 영상이 끊기면 즉시 끈다. 다음 effect가 이 변화를 보고 중립값을 보낸다.
  useEffect(() => {
    if (!isFullscreen || !canControl || state !== 'live') {
      setControlActive(false);
    }
  }, [isFullscreen, canControl, state]);

  // 조종 입력 — 방향키를 누르고 있는 동안 DRIVE_PUBLISH_INTERVAL_MS마다 현재 상태를
  // LiveKit data 채널로 방 전체에 보낸다(서버는 이 경로에 없다). 페이로드는 임베디드
  // 요청 규약({steer, throttle}, motor.py 부호 그대로)을 따른다 — destinationIdentities를
  // 안 주는 것도 참조 구현과 맞춘 것이다(우리 방은 로봇 1대당 하나라 브로드캐스트해도
  // 그 로봇에게만 도달한다).
  // 키를 안 눌러도 중립값(0,0)을 계속 보낸다 — 라파가 무신호를 데드맨 타임아웃으로
  // 보고 정지시키므로, 조용히 멈추는 게 아니라 "정지하라"는 신호를 계속 줘야 한다.
  useEffect(() => {
    if (!controlActive) return;

    const encoder = new TextEncoder();

    const publish = (throttle: number, steer: number) => {
      const room = roomRef.current;
      if (!room) return;
      const payload = { steer, throttle };
      room.localParticipant
        .publishData(encoder.encode(JSON.stringify(payload)), { reliable: true })
        .catch(() => {});
    };

    // 물리 키보드 입력 — pressKey/releaseKey를 통해 D패드 터치 입력과 같은 pressedRef를
    // 공유한다(둘 중 어느 쪽으로 눌러도 같은 상태가 된다).
    const handleKeyDown = (event: KeyboardEvent) => {
      if (!isDriveKey(event.key)) return;
      event.preventDefault();
      pressKey(event.key);
    };
    const handleKeyUp = (event: KeyboardEvent) => {
      if (!isDriveKey(event.key)) return;
      event.preventDefault();
      releaseKey(event.key);
    };
    // 창 포커스를 잃으면(alt+tab 등) keyup을 못 받을 수 있다 — 눌림 상태를 비워
    // 로봇이 계속 그 방향으로 가는 걸 막는다.
    const handleBlur = () => releaseAllKeys();

    window.addEventListener('keydown', handleKeyDown);
    window.addEventListener('keyup', handleKeyUp);
    window.addEventListener('blur', handleBlur);

    const timer = setInterval(() => {
      const { throttle, steer } = computeDrive(pressedRef.current);
      publish(throttle, steer);
    }, DRIVE_PUBLISH_INTERVAL_MS);

    return () => {
      clearInterval(timer);
      window.removeEventListener('keydown', handleKeyDown);
      window.removeEventListener('keyup', handleKeyUp);
      window.removeEventListener('blur', handleBlur);
      releaseAllKeys();
      publish(0, 0); // 조종 종료 — 마지막으로 정지값을 한 번 더 못박는다.
    };
  }, [controlActive, robotUid, pressKey, releaseKey, releaseAllKeys]);

  const toggleFullscreen = () => {
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
    } else {
      containerRef.current?.requestFullscreen().catch(() => {});
    }
  };

  // 자율주행 시작/중지 — 조종 신호와 같은 data 채널에 딱 한 번만 보낸다(AUTO_MODE_FRONTEND.md
  // 확정 계약). 조종값처럼 반복 발행하면 안 된다 — 헷갈리기 쉬운 지점이라 별도 헬퍼로 분리했다.
  const toggleAutoMode = () => {
    const room = roomRef.current;
    if (!room || !canControl || state !== 'live') return;

    const next = !autoMode;
    const payload = { mode: next ? 'AUTO' : 'MANUAL' };
    room.localParticipant
      .publishData(new TextEncoder().encode(JSON.stringify(payload)), { reliable: true })
      .catch(() => {});
    setAutoMode(next);
  };

  const statusLabel =
    state === 'live'
      ? '실시간'
      : state === 'error'
        ? '연결 끊김'
        : state === 'waiting'
          ? '대기 중'
          : state === 'connecting'
            ? '연결 중'
            : '대기';

  // throttle·steer는 독립된 축이라 동시에 눌리면 대각 이동(예: 전진+좌회전)이 된다 —
  // 라벨도 그 조합을 그대로 보여준다(둘 다 0이면 정지, 하나만 있으면 그것만, 둘 다
  // 있으면 "전진+좌회전"처럼 합쳐서 표기).
  const { throttle: activeThrottle, steer: activeSteer } = computeDrive(pressedKeys);
  const throttleLabel = activeThrottle > 0 ? '전진' : activeThrottle < 0 ? '후진' : null;
  const steerLabel = activeSteer < 0 ? '좌회전' : activeSteer > 0 ? '우회전' : null;
  const directionLabel = !controlActive
    ? null
    : throttleLabel && steerLabel
      ? `${throttleLabel}+${steerLabel}`
      : (throttleLabel ?? (steerLabel ? `제자리 ${steerLabel}` : '정지'));

  const spectatorNote = !started
    ? null
    : controlActive
      ? `조종 중 — 방향키로 주행하세요 (현재: ${directionLabel})`
      : !isFullscreen
        ? '관전 모드 — 전체화면으로 전환하면 조종할 수 있습니다.'
        : canControl
          ? '조종 버튼을 누르면 방향키로 주행할 수 있습니다.'
          : '조종 권한이 아직 열리지 않았습니다.';

  return (
    <div
      ref={containerRef}
      className={`RobotVideoPlayer${isFullscreen ? ' RobotVideoPlayer--fullscreen' : ''}`}
    >
      {/* eslint-disable-next-line jsx-a11y/media-has-caption */}
      <video ref={videoRef} className="RobotVideoPlayer-video" autoPlay playsInline muted />

      {state === 'idle' ? (
        <div className="RobotVideoPlayer-placeholder">
          <div className="RobotVideoPlayer-start">
            <p>영상 연결을 시작하지 않았습니다.</p>
            <button
              type="button"
              className="RobotVideoPlayer-start-button"
              onClick={() => setStarted(true)}
            >
              라이브 영상 보기
            </button>
          </div>
        </div>
      ) : (
        state !== 'live' && (
          <div className="RobotVideoPlayer-placeholder">
            <p>
              {state === 'error'
                ? (error ?? '영상 연결이 끊겼습니다.')
                : state === 'waiting'
                  ? '로봇이 응답하기를 기다리는 중입니다...'
                  : '영상에 연결하는 중입니다...'}
            </p>
          </div>
        )
      )}

      <div className="RobotVideoPlayer-header">
        <div className="RobotVideoPlayer-badges">
          <span className={`RobotVideoPlayer-live-badge RobotVideoPlayer-live-badge--${state}`}>
            <span className="RobotVideoPlayer-live-dot" />
            {statusLabel}
          </span>
          {autoMode && (
            <span className="RobotVideoPlayer-auto-badge">
              <span className="RobotVideoPlayer-live-dot" />
              자율주행 중
            </span>
          )}
          <span className="RobotVideoPlayer-name">{robotName}</span>
        </div>
        <div className="RobotVideoPlayer-actions">
          {viewerCount !== null && (
            <span className="RobotVideoPlayer-viewers">시청 {viewerCount}명</span>
          )}
          <button
            type="button"
            className={`RobotVideoPlayer-auto-button${
              autoMode ? ' RobotVideoPlayer-auto-button--active' : ''
            }`}
            onClick={toggleAutoMode}
            disabled={!canControl || state !== 'live'}
            title={canControl ? undefined : '조종 권한이 아직 열리지 않았습니다.'}
          >
            {autoMode ? '자율주행 중지' : '자율주행 시작'}
          </button>
          {isFullscreen && (
            <button
              type="button"
              className={`RobotVideoPlayer-control-button${
                controlActive ? ' RobotVideoPlayer-control-button--active' : ''
              }`}
              onClick={() => setControlActive((current) => !current)}
              disabled={!canControl || state !== 'live'}
              title={canControl ? undefined : '조종 권한이 아직 열리지 않았습니다.'}
            >
              {controlActive ? '조종 종료' : '조종'}
            </button>
          )}
          <button
            type="button"
            className="RobotVideoPlayer-fullscreen-button"
            onClick={toggleFullscreen}
            aria-label={isFullscreen ? '전체화면 종료' : '전체화면으로 보기'}
          >
            {isFullscreen ? (
              <svg width="16" height="16" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                <path
                  d="M6 2v3a1 1 0 0 1-1 1H2M10 2v3a1 1 0 0 0 1 1h3M6 14v-3a1 1 0 0 0-1-1H2M10 14v-3a1 1 0 0 1 1-1h3"
                  stroke="currentColor"
                  strokeWidth="1.5"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            ) : (
              <svg width="16" height="16" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                <path
                  d="M2 6V3a1 1 0 0 1 1-1h3M14 6V3a1 1 0 0 0-1-1h-3M2 10v3a1 1 0 0 0 1 1h3M14 10v3a1 1 0 0 1-1 1h-3"
                  stroke="currentColor"
                  strokeWidth="1.5"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            )}
          </button>
        </div>
      </div>

      {/* 원래는 물리 키보드로 눌린 방향키를 보여주기만 하는 장식(aria-hidden 스팬)이었다 —
          모바일에는 물리 키보드가 없어서 "조종" 버튼을 눌러도 이 화면으로는 아예 조종할
          방법이 없었다. Pointer 이벤트(마우스·터치 공통)로 눌림 상태를 직접 pressKey/
          releaseKey에 연결해 버튼 자체가 실제 입력 수단이 되게 한다. */}
      {controlActive && (
        <div className="RobotVideoPlayer-dpad">
          <DpadButton direction="up" label="전진" pressed={pressedKeys.has('ArrowUp')} onPress={() => pressKey('ArrowUp')} onRelease={() => releaseKey('ArrowUp')} />
          <DpadButton direction="left" label="좌회전" pressed={pressedKeys.has('ArrowLeft')} onPress={() => pressKey('ArrowLeft')} onRelease={() => releaseKey('ArrowLeft')} />
          <DpadButton direction="down" label="후진" pressed={pressedKeys.has('ArrowDown')} onPress={() => pressKey('ArrowDown')} onRelease={() => releaseKey('ArrowDown')} />
          <DpadButton direction="right" label="우회전" pressed={pressedKeys.has('ArrowRight')} onPress={() => pressKey('ArrowRight')} onRelease={() => releaseKey('ArrowRight')} />
        </div>
      )}

      {spectatorNote && <p className="RobotVideoPlayer-spectator-note">{spectatorNote}</p>}
    </div>
  );
}

const DPAD_ICONS: Record<'up' | 'left' | 'down' | 'right', string> = {
  up: '▲',
  left: '◀',
  down: '▼',
  right: '▶',
};

interface DpadButtonProps {
  direction: 'up' | 'left' | 'down' | 'right';
  label: string;
  pressed: boolean;
  onPress: () => void;
  onRelease: () => void;
}

// 눌림·해제를 pointerdown/up/leave/cancel로 처리한다 — Pointer Events는 마우스·터치·펜을
// 하나의 API로 묶어주므로 touchstart/mousedown을 따로 나눌 필요가 없다. pointerleave·
// pointercancel까지 release에 묶어야, 누른 채 버튼 밖으로 손가락을 끌거나 브라우저가
// 도중에 제스처를 가로채도 로봇이 그 방향으로 계속 가는 걸 막을 수 있다(물리 키보드의
// blur 안전장치와 같은 이유).
function DpadButton({ direction, label, pressed, onPress, onRelease }: DpadButtonProps) {
  return (
    <button
      type="button"
      className={`RobotVideoPlayer-dpad-key RobotVideoPlayer-dpad-key--${direction}${
        pressed ? ' RobotVideoPlayer-dpad-key--pressed' : ''
      }`}
      aria-label={label}
      onPointerDown={(event) => {
        event.preventDefault();
        onPress();
      }}
      onPointerUp={onRelease}
      onPointerLeave={onRelease}
      onPointerCancel={onRelease}
      onContextMenu={(event) => event.preventDefault()}
    >
      {DPAD_ICONS[direction]}
    </button>
  );
}

export default RobotVideoPlayer;
