# 조종(주행) DataChannel 스펙

> **대상**: `java_backend/` 담당자, `embedded_device/` 담당자
> **작성 배경**: 로봇 관리 페이지에 키보드 조종 UI(프론트)를 먼저 구현했다.
> 실제로 로봇이 움직이려면 백엔드가 조종권(`canControl`)을 실제로 내려주고,
> 임베디드가 이 메시지를 받아 모터를 돌려야 한다. 이 문서는 그 둘 사이의 **wire 계약**이다.
>
> **v2 갱신 (2026-08)**: 임베디드팀이 LiveKit 데이터 채널 수신을 실제로 테스트하고
> [`EMBEDDED_FRONTEND_HANDOFF.md`](EMBEDDED_FRONTEND_HANDOFF.md)를 넘겨줬다. **5장의 메시지
> 포맷은 이 문서 v1에서 `topics.json` 기반으로 추측했던 것과 다르다 — 실제로 검증된
> `EMBEDDED_FRONTEND_HANDOFF.md` 쪽이 정답이고, 프론트는 이미 그에 맞춰 구현을 고쳤다.**
> 아래 5장은 그 확정 계약을 반영해 다시 썼다.
>
> 프론트 구현: [react_frontend/src/components/RobotVideoPlayer.tsx](../react_frontend/src/components/RobotVideoPlayer.tsx)
> 이미 있는 관련 문서: `docs/API_SPEC.md`(WebSocket 조종 초안, 구식), `embedded_device/topics.json`(MQTT 계약,
> **주행에는 더 이상 안 씀 — 아래 4절**), `embedded_device/PROTOCOL.md`,
> [`EMBEDDED_FRONTEND_HANDOFF.md`](EMBEDDED_FRONTEND_HANDOFF.md)(임베디드팀이 준 검증된 원본 계약).
> 이 문서는 **그 위에 얹히는 조종 전용 보강 문서**다 — 기존 문서를 대체하지 않는다.

---

## 1. 왜 새 문서가 필요한가

기존 계획 두 개가 이미 코드 주석에만 흩어져 있고, 서로 다른 저장소(`java_backend`/`embedded_device`)라 담당자가 서로의 코드를 못 본다.

- `java_backend`의 `RobotCommandPublisher.java`(184-195행 근처) 주석: *"조종 명령이 DataChannel 로 옮겨간 지금..."*, *"이 경로는 LiveKit 전환으로 폐기됐다. 지금 라파는 cmd 를 구독하지 않는다."* → **백엔드는 이미 "조종은 LiveKit DataChannel"이라고 가정하고 있다.**
- `embedded_device`의 `orincar_node.py`(5행) 주석: *"LiveKit — 카메라 영상 송출 (영상 전용, DataChannel 미사용)"* → **임베디드는 아직 MQTT(`mqtt_control.py`)로만 조종을 받는다.**

즉 두 쪽 다 "언젠가 DataChannel로 간다"는 건 알지만 정확한 메시지 포맷을 정한 문서가 없었다. 이 문서가 그 포맷을 고정한다.

---

## 2. 지금 상태 (2026-08 기준, 코드 근거)

| 구성요소 | 상태 | 근거 |
|---|---|---|
| 프론트 — 조종 UI + 발행 | **완료** | `RobotVideoPlayer.tsx` — 전체화면에서 "조종" 버튼, 방향키 입력을 10Hz로 `publishData()` 발행. `EMBEDDED_FRONTEND_HANDOFF.md` 계약대로 `{linear, angular}` |
| 백엔드 — `canControl` | **항상 `false`로 하드코딩** | `StreamSessionService.java` `toResponse()`: `false, // canControl — 워치독 확인 전까지 조종을 열지 않는다` — **아직 안 바뀜, 이 문서 v2에서도 변경 없음** |
| 백엔드 — 조종권 획득 API | **존재하지 않음** | `startOrRenew()`(시청 시작)는 무조건 `issueViewerToken(robotUid, userId, false)`를 부른다. "이 사용자에게 조종권을 준다"는 엔드포인트 자체가 없다 — 지금 있는 건 OWNER 전용 비상 회수(`forceRelease`)뿐 |
| 임베디드 — LiveKit 데이터 수신 | **완료(테스트됨)** | `EMBEDDED_FRONTEND_HANDOFF.md` — 임베디드팀이 직접 검증. 단 실제 모터 연결은 아직: "현재 파이는 값을 로그로 찍고 모의 실행합니다" |
| 임베디드 — 조종 로직(모터 매핑) | **미완료** | 위 항목과 같은 근거 — 수신은 되지만 `motor.set_drive()`로 이어지는 실제 배선은 로봇팀이 이후 작업 |
| E-stop | **MQTT 유지, 변경 없음** | 아래 4절 참고. `EMBEDDED_FRONTEND_HANDOFF.md` 1장도 동일하게 확인해준다("스트림 START/STOP·센서 텔레메트리 등은 MQTT") |

**한 줄 요약**: 프론트는 확정 계약대로 다시 구현 완료. 임베디드는 데이터 수신까지는 검증했고 실제 모터 매핑이 남았다. 백엔드는 여전히 "조종권을 내려주는 로직 자체"가 없는 상태 그대로다 — 이번 임베디드 핸드오프와는 별개로 진행해야 한다.

---

## 3. 아키텍처

```
[React 웹]                     [LiveKit Room: {robotUid}]                [라즈베리파이]
   │                                                                            │
   │  publishData()  ──────────────────────────────────────────────────────►  │
   │  (조종 — linear/angular, 10Hz, DataChannel)                    on data_received
   │                                                                            │
   │  ◄────────────────────────────────────────────────────────────  publish_track()
   │  (영상 — 카메라, WebRTC)                                                   │

[React 웹] ──HTTP──► [Spring 백엔드] ──MQTT devices/{device_id}/cmd/estop──► [라즈베리파이]
                       (E-stop만 서버 경유 — 아래 4절)
```

- **영상**은 지금처럼 라파 → LiveKit 트랙 발행 → 프론트 구독. 변경 없음.
- **주행(MOVE)**은 프론트 → LiveKit DataChannel → 라파 직행. **서버는 이 경로에 없다** — 토큰만 발급했을 뿐 명령이 지나가지 않는다.
- **E-stop**만 여전히 서버가 MQTT로 보낸다.

---

## 4. 채널을 나누는 이유 — 주행은 DataChannel, E-stop은 MQTT

헷갈리기 쉬운 지점이라 명시한다.

| 명령 | 경로 | 이유 |
|---|---|---|
| 주행(MOVE) | LiveKit DataChannel (프론트 → 라파 직행) | 10Hz 고빈도, 최신값만 의미 있음, 서버가 중계할 이유가 없다(지연만 늘어난다) |
| E-stop | MQTT (`RobotCommandPublisher.publishEstop`, 서버 경유) | **강제 회수(7.4, OWNER)** 같은 "서버가 판단해서 로봇을 세워야 하는" 경우가 있다 — 이건 특정 뷰어의 DataChannel 세션에 묶여 있지 않다. 조종자의 브라우저가 얼어붙었어도 서버가 독립적으로 세울 수 있어야 한다 |

**임베디드팀 확인 필요 🔴 (v2에도 여전히 미결)**: `mqtt_control.py`의 `cmd_drive` 토픽(MQTT)을 이번 전환으로 완전히 폐기할지, 아니면 DataChannel과 병행(예: 폴백)할지. `EMBEDDED_FRONTEND_HANDOFF.md`는 이 질문에 답하지 않는다(그 문서는 프론트-임베디드 인터페이스만 다룬다). 병행하면 두 경로가 동시에 `motor.set_drive()`를 호출할 수 있어 마지막에 이긴 쪽이 뭔지 애매해진다 — **권장은 완전 폐기**(DataChannel 하나만) 이지만 최종 결정은 임베디드팀 몫이다.

---

## 5. Wire 프로토콜 (v2 — `EMBEDDED_FRONTEND_HANDOFF.md` 확정 계약)

> v1(위 1~4절)은 `topics.json`의 MQTT `cmd_drive` 스키마를 그대로 재사용하자는 **추측**이었다.
> 임베디드팀이 실제로 테스트한 계약은 필드명·부호·전송 옵션이 전부 다르다.
> **아래가 실제로 프론트가 보내고 있는 값이다.**

### 5.1 Room / 참가자

기존 영상용 Room을 그대로 쓴다. **새 Room이나 새 토큰이 필요 없다.**

- Room 이름: `{robotUid}` (`LiveKitRoom.of(robotUid)`, 기존과 동일)
- 발신자(프론트, 조종자): identity `user-{userId}` (`LiveKitRoom.userIdentity`)
- 수신자(라파): identity `{robotUid}-drive` (`DeviceType.identityOf`, 기존과 동일)

**참고**: `EMBEDDED_FRONTEND_HANDOFF.md`는 자체 단독 테스트(`web/index.html`)에서 고정값
`robot-room`/`pi-01`을 썼지만, 그 문서 5장 표에 **"로봇 1대 기준. 다대면 `robot-<id>`로
확장"**이라고 스스로 명시해뒀다 — 우리 백엔드가 이미 하고 있는 `robotUid` 기반 방식과 정확히
같은 패턴이다. 그래서 **접속(Room/토큰) 쪽은 지금 코드를 바꾸지 않았다.** 새로 확정된 건
아래 5.3~5.5의 **주행신호 메시지 자체**뿐이다.

### 5.2 권한(grants) — 데이터 수신 실측 완료

- **라파(장치) 토큰은 이미 `canPublishData=true`다** (`LiveKitTokenService.issueDeviceToken()`, 66행 — 원래 텔레메트리용으로 열어둔 것). `canSubscribe=false`인 채로도 데이터 채널 수신이 되는지가 v1의 미결 항목이었는데, **`EMBEDDED_FRONTEND_HANDOFF.md`가 이미 이 경로로 테스트를 마쳤으므로 해결된 것으로 본다.**
- **뷰어(프론트) 토큰의 `canPublishData`가 곧 조종 락이다** (`issueViewerToken(robotUid, userId, canControl)`, 78행 주석). `canControl=false`인 세션은 SDK 호출 자체가 서버에서 거부된다 — 프론트가 굳이 버튼을 숨기지 않아도 안전하지만, 지금 프론트는 UX상 버튼을 비활성화해둔다.
- **이미 발급된 토큰은 회수되지 않는다** (78행 주석). 조종 중간에 권한을 뺏으려면(예: 강제 회수) `RoomServiceClient.updateParticipant`로 실시간 강등이 필요하다 — 새 토큰 재발급이 아니다. **6.1절 참고.**

### 5.3 메시지 포맷 (JSON) ★ v1에서 바뀐 부분

`EMBEDDED_FRONTEND_HANDOFF.md` 4장 계약. `embedded_device/topics.json`의 MQTT `cmd_drive`와는
**이름도 부호도 다른 별개의 스키마**다 — 혼동하지 말 것.

```json
{ "linear": 0.4, "angular": 0.0 }
```

| 필드 | 타입 | 의미 | 부호 규약 |
|---|---|---|---|
| `linear` | number | 전/후진 속도 | **+ 전진 / − 후진** |
| `angular` | number | 회전 속도 | **+ 좌회전 / − 우회전** |

**MQTT `cmd_drive`(`topics.json`)와의 차이 — 헷갈리기 가장 쉬운 지점:**

| | LiveKit 주행신호 (이 절) | MQTT `cmd_drive` (`topics.json`, 미사용 중) |
|---|---|---|
| 필드명 | `linear`, `angular` | `throttle`, `steer` |
| 회전 부호 | `angular` **+가 좌회전** | `steer` **음수가 좌회전** (반대!) |
| 부가 필드 | 없음 (`t`/`seq`/`ts` 없음) | `t`, `seq`, `ts` 있음 |
| 순서 보장 | `reliable:true`로 전송 자체가 보장 → 별도 `seq` 불필요 | QoS 0라 `seq`로 역전 패킷을 직접 걸러야 함 |

`motor.py`의 `_mix()`가 받는 `steer` 부호(음수=좌회전)와 이 문서의 `angular` 부호(양수=좌회전)가
**정반대**이므로, 임베디드가 수신 핸들러에서 모터로 이어붙일 때 **부호를 뒤집어야 한다**
(`steer = -angular`로 변환하거나, `_mix()` 호출부에서 부호를 맞춰야 한다). 이건 이 문서가 확정할
수 없고 임베디드팀이 실제 배선에서 결정할 부분이다 — 6.2절 참고.

값 범위는 정해진 상한이 없다(`EMBEDDED_FRONTEND_HANDOFF.md`도 "스케일은 임시값, 로봇팀과
합의 필요"라고 명시). **지금 프론트는 키보드 On/Off라 항상 -1 / 0 / 1 중 하나만 보낸다** — 상/하만
누르면 `angular=0`, 좌/우만 누르면 `linear=0`이라 좌우만 누르면 제자리 회전이 된다.

### 5.4 LiveKit `publishData` 옵션 ★ v1에서 바뀐 부분

프론트가 실제로 호출하는 형태 (`RobotVideoPlayer.tsx`), `EMBEDDED_FRONTEND_HANDOFF.md` 4장의
`sendDrive()` 예시와 동일하게 맞췄다:

```ts
room.localParticipant.publishData(
  new TextEncoder().encode(JSON.stringify({ linear, angular })),
  { reliable: true }   // v1은 reliable:false였다 — 임베디드팀 확정 계약은 true(순서·도달 보장)
);
```

`destinationIdentities`/`topic` 옵션은 **주지 않는다**(브로드캐스트). 참조 구현도 그렇게 하고
있고, 어차피 룸이 로봇 1대당 하나라 브로드캐스트해도 그 로봇(과 같은 방의 다른 시청자)에게만
간다 — 다른 로봇으로 새는 경로 자체가 없다.

### 5.5 발행 주기 — 키를 안 눌러도 계속 보낸다

- 주기: **100ms (10Hz)** — `EMBEDDED_FRONTEND_HANDOFF.md` 권장 범위(5~10Hz) 중 상단을 택했다. v1의 20Hz(`topics.json` 기준)에서 낮췄다.
- **조종 모드가 켜져 있는 동안은 방향키를 하나도 안 눌러도 `{linear:0, angular:0}`을 계속 보낸다** — 데드맨 하트비트. `EMBEDDED_FRONTEND_HANDOFF.md`도 동일하게 권장한다("신호 유실 시 로봇이 계속 달리는 것을 방지").
- 조종 모드를 끌 때(버튼 재클릭, 전체화면 종료, 조종권 회수, 컴포넌트 언마운트) **정지값을 마지막으로 한 번 더 보내고** 발행을 멈춘다.

**여전히 미결 🔴**: 정확한 데드맨 타임아웃 값. `EMBEDDED_FRONTEND_HANDOFF.md`도 "로봇팀과
타임아웃 정책 합의 권장"이라고만 하고 구체적인 ms 값을 주지 않았다. 10Hz(100ms 간격)가
실제 타임아웃보다 충분히 촘촘한지 임베디드팀 확인 필요.

---

## 6. 각 팀이 할 일

### 6.1 백엔드 — `canControl`을 실제로 계산하기

지금은 상수 `false`라 사실상 "조종권을 주는 로직 자체가 없다." 새로 설계해야 할 것:

1. **조종권 획득 엔드포인트.** 지금 있는 건 시청 시작(`POST /robots/{uid}/stream-sessions`, 항상 관전 전용)과 OWNER 강제 회수(`POST /robots/{uid}/control/force-release`)뿐이다. "이 팀원이 지금부터 조종한다"를 표시할 API가 필요하다.
2. **배타적 락.** 한 로봇을 동시에 두 명이 조종하면 안 된다 — `docs/API_SPEC.md` 7.3에 이미 설계된 세션 규칙(PING 3초/타임아웃 10초/재획득 허용)과 `ControlSessionMapper`/`control_sessions` 테이블이 있으니 **그 인프라를 재사용**하는 걸 권장한다(WebSocket 대신 이 값으로 `canControl` 여부만 판단하는 방향).
3. **권한이 생기면 토큰을 다시 내려줘야 한다.** `issueViewerToken(robotUid, userId, true)`로 재발급하거나(프론트가 재연결), 이미 접속 중인 세션이면 `RoomServiceClient.updateParticipant`로 실시간 강등/승격해야 한다(5.2절 — 기존 토큰은 회수 안 됨).
4. **워치독 확인이 선행 조건.** `TODO.md` B-3 / 이 저장소 `CLAUDE.md` 안전 규칙 3번 — 라파가 "MOVE 무신호 시 자동 정지"하는 게 실제로 동작하는지 데모로 확인되기 전에는 위 1~3번을 만들어도 `canControl`을 열면 안 된다. **이 확인 자체는 임베디드팀 몫**이니 서로 조율 필요.

### 6.2 임베디드 — 남은 것: 실제 모터 매핑

데이터 수신 자체는 `EMBEDDED_FRONTEND_HANDOFF.md`에서 이미 검증됐다("현재 파이는 값을 로그로
찍고 모의 실행합니다"). 남은 작업:

1. **부호 변환.** 5.3절 표대로 `angular`(+가 좌회전)를 `motor.py`의 `steer`(음수가 좌회전)로
   넘길 때 부호를 뒤집어야 한다 — `steer = -angular`. `linear` → `throttle`은 부호가 같아
   그대로 넘기면 된다.
2. **워치독과 연결.** 받은 `{linear, angular}`를 `mqtt_control.py`의 `state.last_cmd_at` /
   `state.throttle` / `state.steer`에 반영하고 `motor.set_drive()`를 호출하도록 잇는다 — 그러면
   기존 워치독(`watchdog_loop`)이 전송 경로가 MQTT든 DataChannel이든 그대로 동작한다. 코드
   구조상 `mqtt_control.py`의 `_handle_drive()`를 참고해 같은 자리에서 처리하는 걸 권장.
3. **`estop` 상태 존중.** `_handle_drive()`의 97-102행처럼, `state.estop`이 켜져 있으면 DataChannel로
   들어온 주행값도 무시해야 한다 — E-stop은 여전히 MQTT로 별도로 온다(4절).
4. 4절의 미결 사항(MQTT `cmd_drive` 폐기 여부)을 먼저 결정한 뒤 착수하는 걸 권장한다 — 안 그러면 두 경로가 동시에 `motor.set_drive()`를 부를 수 있다.
5. 5.5절의 데드맨 타임아웃 실측값을 공유해달라(프론트의 10Hz 발행 주기가 충분한지 상호 확인용).

---

## 7. 미결 사항 요약 🔴

| # | 항목 | 담당 | 상태 |
|---|---|---|---|
| 1 | MQTT `cmd_drive` 완전 폐기 vs 병행 | 임베디드 | 미결 |
| 2 | `angular`↔`steer` 부호 반전을 실제 배선에 반영 | 임베디드 | 미결 (5.3절 표) |
| 3 | 데드맨 타임아웃 실측값 (10Hz가 충분히 촘촘한지) | 임베디드 | 미결 |
| 4 | 조종권 획득 API 설계 (신규) | 백엔드 | 미결 |
| 5 | 워치독 실동작 데모 확인 — 이게 끝나기 전엔 `canControl` 열지 않는다 | 임베디드 → 백엔드에 확인 회신 | 미결 |
| ~~6~~ | ~~라파 토큰이 `canSubscribe=false`인 채로 데이터 수신이 실제로 되는지~~ | 임베디드 | **해결** — `EMBEDDED_FRONTEND_HANDOFF.md`로 실측 확인됨 |
| ~~7~~ | ~~정확한 메시지 포맷~~ | — | **해결** — 5.3절 |
| ~~8~~ | ~~Room/identity를 로봇별로 나눌지~~ | — | **해결** — `EMBEDDED_FRONTEND_HANDOFF.md` 5장이 다대 확장 시 `robot-<id>` 패턴을 스스로 명시, 기존 구현과 일치 |

---

## 8. 체크리스트

- [ ] (임베디드) 데드맨 타임아웃 실측값 공유
- [ ] (임베디드) MQTT `cmd_drive` 폐기 여부 결정
- [ ] (임베디드) DataChannel로 받은 `{linear, angular}`를 `motor.set_drive()`로 연결 (부호 반전 포함, 6.2절)
- [ ] (임베디드) `estop` 상태일 때 DataChannel 주행값 무시하는 로직 유지
- [ ] (임베디드) 워치독 "무신호 시 자동 정지" 데모 확인 → 백엔드에 통보
- [ ] (백엔드) 조종권 획득/배타적 락 API 설계 (`control_sessions` 재사용 검토)
- [ ] (백엔드) 워치독 확인 통보 받은 뒤 `canControl` 실제 계산 로직으로 교체
- [ ] (백엔드) 조종권 승격/강등 시 `RoomServiceClient.updateParticipant` 연동
- [x] (프론트) `EMBEDDED_FRONTEND_HANDOFF.md` 계약대로 `RobotVideoPlayer.tsx` 갱신 완료
