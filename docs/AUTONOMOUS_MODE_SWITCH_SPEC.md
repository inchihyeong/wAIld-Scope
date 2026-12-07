# 자율주행 ⇄ 수동조종 모드 전환 스펙

> **대상**: `embedded_device/` 담당자
> **작성 배경**: 자율주행(AprilTag 추종)이 추가되면서 로봇이 "지금 자율주행 중인지,
> 사람이 조종 중인지"를 판단해야 한다. 이 문서는 그 전환 규칙의 wire 계약이다.
>
> **결론 먼저 — 이 문서가 요구하는 새 프로토콜은 없다.** 새 MQTT 토픽도, 새 DataChannel
> 메시지 타입도, 새 백엔드 API도 필요 없다. **임베디드 쪽 로직 추가만으로 끝난다.**
> 프론트/백엔드는 지금 스펙대로 이미 하던 걸 그대로 하면 된다.
>
> 관련 문서: [`DRIVE_DATACHANNEL_SPEC.md`](DRIVE_DATACHANNEL_SPEC.md)(수동조종 wire 계약),
> [`젯슨-라즈베리-내부-통신-명세서.md`](../core_ai/docs/젯슨-라즈베리-내부-통신-명세서.md)(AprilTag
> 제어 포즈 wire 계약, 아래 §6·§7이 여기 §3.3을 그대로 가져온다), `embedded_device/PROTOCOL.md`,
> `embedded_device/topics.json`

---

## 1. 왜 새 프로토콜이 필요 없는가

수동조종은 이미 "조종 모드가 켜져 있는 동안은 방향키를 안 눌러도 계속 발행하고,
끌 때 발행을 멈춘다"는 규칙으로 설계돼 있다(`DRIVE_DATACHANNEL_SPEC.md` §5.5). 즉
**드라이브 패킷이 오고 있다는 사실 자체가 이미 "지금 사람이 조종 중이다"라는 신호**다.
따로 "모드 전환" 메시지를 만들 필요 없이, 이 패킷의 존재/부재로 모드를 파생시키면 된다.

- 드라이브 패킷 수신 → 즉시 `MANUAL`
- 드라이브 패킷이 일정 시간 이상 끊김(사용자가 "조종 종료"를 눌러 발행을 멈췄든,
  연결이 끊겨서 안 오든 Pi 입장에선 구분할 이유가 없다) → `AUTO`로 복귀

프론트는 "조종" 버튼 눌러서 발행 시작, "조종 종료" 버튼 눌러서 발행 중단하는 지금 동작
그대로면 된다. 백엔드도 이 전환 로직에 관여하지 않는다.

---

## 2. 지금 상태 요약

| 구성요소 | 상태 |
|---|---|
| 수동조종 입력 (DataChannel `{linear, angular}`) | 프론트 발행은 완료, Pi 수신은 검증됐지만 실제 모터 연결은 미완 (`DRIVE_DATACHANNEL_SPEC.md` §2) |
| 자율주행 입력 (`robot/control/apriltag`) | 젯슨 쪽 발행(`publisher.py`)은 완료. **Pi 쪽 소비자가 아예 없음** — 이번에 새로 작성 |
| E-stop | 기존 그대로, 모드와 무관하게 항상 최우선. 이 문서에서 변경 없음 |

---

## 3. 아키텍처

```
[React 웹]  ──DataChannel(linear/angular, 10Hz)──►  [Pi]
                                                        │  드라이브 패킷 존재 → MANUAL
                                                        │  패킷 끊김(임계값 초과) → AUTO
                                                        ▼
[젯슨]  ──MQTT robot/control/apriltag(10~30Hz)──►  [Pi:로컬 mosquitto]
              (Pi 자신의 브로커, 클라우드 브로커와 별개)      │  AUTO일 때만 반영
                                                        ▼
                                              단일 중재점 (_apply_drive)
                                                        │
                                                        ▼
                                                  motor.set_drive()

[서버] ──MQTT cmd/estop(클라우드 브로커)──► [Pi]  (모드 무관 항상 최우선, 변경 없음)
```

핵심은 **모터를 부르는 지점을 하나로 좁히고, 그 앞에서 소스가 `state.mode`와 일치하는지
검사하는 것**이다. 지금 `mqtt_control.py`의 `_handle_drive()`가 `motor.set_drive()`를
직접 부르는데, 자율주행 소비자가 생기면 두 소스가 동시에 모터를 부를 수 있어 이 구조로는
안 된다.

---

## 4. 모드 상태 머신

`state.mode`: `"MANUAL"` | `"AUTO"`. 기본값은 **`AUTO`** (부팅 직후 아무 신호도 없으면
AprilTag 워치독이 바로 정지시키므로 안전 — §6 참고).

| 이벤트 | 전이 |
|---|---|
| 드라이브 패킷 수신 (DataChannel, 혹은 아직 폐기 안 됐다면 레거시 MQTT `cmd_drive`) | 즉시 `MANUAL` |
| 드라이브 패킷 무수신이 **모드 복귀 임계값**(§5) 이상 지속 | `AUTO`로 복귀 |
| `estop` 수신 | 모드와 무관하게 즉시 모터 정지. 모드 값 자체는 바꾸지 않는다 — `clear_estop` 후 원래 모드로 그대로 이어감 |

의도적 종료("조종 종료" 버튼)와 연결 끊김을 구분하지 않는다. 둘 다 "패킷이 안 온다"는
동일한 신호로 처리한다 — 백엔드가 세션 종료 사유를 판단해줄 필요가 없다는 뜻이고, 이게
이 설계에서 백엔드 작업이 빠지는 이유다.

---

## 5. 임계값

| 상수 | 값 | 근거 |
|---|---|---|
| MANUAL 모터 정지 워치독 | 0.8초 (기존 `config.json`의 `safety.watchdog_timeout_sec`) | 기존 값, 변경 없음 |
| **MANUAL → AUTO 모드 복귀 임계값** | 신규. 모터 정지 워치독(0.8초)보다는 넉넉히 길게 (예: 2~3초 정도부터 시작해 실측 튜닝) | 모터가 이미 멈춘 뒤에도 잠깐 여유를 둬서, 사람이 짧게 끊겼다가 다시 조종하려는 경우 AUTO로 넘어갔다가 바로 다시 MANUAL로 튕기는 걸 방지 |
| AUTO pose stale 판정 | `timestamp`가 0.5초 이상 과거면 폐기 | 젯슨-라즈베리 명세 §3.3 |
| AUTO 서행 전환 | pose 0.5초 이상 미수신 | 위 문서 §3.3. **감속 비율 자체는 이 문서가 정하지 않음 — 임베디드 튜닝 필요** |
| AUTO 정지 | pose 1.5초 이상 미수신 | 위 문서 §3.3. **이때 `state.mode`는 `AUTO`로 유지한 채 모터만 정지**시킨다 — 모드를 바꾸는 게 아니라 AUTO 안에서의 안전 정지다 |

모드 복귀 임계값의 실측치는 이 문서가 정할 수 없다 — 실제 테스트하면서 잡아야 한다.

---

## 6. 신규 작성 — AprilTag pose 소비자

- **연결 대상이 다르다는 점 주의**: 지금 `mqtt_control.py`가 붙는 브로커는 클라우드
  (`mqtt.waildscope.site:8883`, mTLS)다. AprilTag 제어 포즈는 **Pi 자신의 로컬
  mosquitto**(`192.168.10.1:1883`, 내부망 전용, TLS 없음)에서 온다 — 별개의 MQTT
  커넥션을 하나 더 열어야 한다 (젯슨-라즈베리 명세 §2).
- 구독 토픽: `robot/control/apriltag`, QoS 0.
- payload: `{tag_id, x, z, yaw, timestamp, detected}` (필드 설명은 젯슨-라즈베리 명세
  §3.2 참고).
- 최소 요구사항:
  - `detected: false`면 조향 입력이 없는 것으로 취급한다(모터에 0을 강제하는 게 아니라
    "이번 프레임엔 줄 값이 없다"로 처리 — AUTO 워치독이 §5의 서행/정지 규칙으로 알아서
    판단하게 둔다).
  - `timestamp`가 0.5초 이상 과거인 메시지는 폐기(stale).
- pose → `(throttle, steer)` 변환 알고리즘 자체는 이 문서가 정하지 않는다 — 튜닝이
  필요한 별도 작업이다. 시작점으로는 `x`(횡오프셋)·`yaw`로 `steer`를, `z`(거리)로
  `throttle`을 유도하는 단순 비례 제어를 권장.

---

## 7. 단일 중재점으로 리팩터링

지금:

```python
# mqtt_control.py _handle_drive() 안에서 바로
motor.set_drive(state.throttle, state.steer)
```

이렇게 바꾼다 (스케치):

```python
def _apply_drive(source: str, throttle: float, steer: float) -> None:
    """모터를 부르는 유일한 지점. source는 "MANUAL" 또는 "AUTO"."""
    if source == "MANUAL":
        state.mode = "MANUAL"          # 패킷 수신 자체가 모드 전이 트리거
        state.manual_last_cmd_at = time.monotonic()
    if state.mode != source:
        return                          # 지금 모드가 아닌 소스의 값은 버린다
    if state.estop:
        motor.stop()
        return
    motor.set_drive(throttle, steer)
```

- 수동조종 핸들러(DataChannel/레거시 MQTT `cmd_drive` 공통)는 `_apply_drive("MANUAL", ...)`을 부른다.
- 신규 AprilTag 소비자는 `_apply_drive("AUTO", ...)`을 부른다.
- 모드 복귀(§5 임계값 초과 시 `AUTO`로 전이)는 워치독 루프에서 `state.mode = "AUTO"`로
  직접 세팅한다 — 이건 `_apply_drive`를 거치지 않는 별도 경로.

레거시 MQTT `cmd_drive`를 계속 병행할지는 `DRIVE_DATACHANNEL_SPEC.md` §7의 미결 항목 1번
그대로 남아있다. 유지하기로 하면 그 경로도 반드시 `_apply_drive("MANUAL", ...)`를 거쳐야
한다 — 안 그러면 여기서 막으려는 경쟁 상태가 그대로 재현된다.

---

## 8. 기존 파일에 손대는 지점

| 파일 | 변경 종류 | 내용 |
|---|---|---|
| `embedded_device/mqtt_control.py` | 수정(소규모) | `_handle_drive()`가 `motor.set_drive()` 직접 호출 → `_apply_drive("MANUAL", ...)` 호출로 교체. `state.mode` 필드 추가 |
| `embedded_device/motor.py` | 변경 없음 | `set_drive`/`stop`/`cleanup` 인터페이스 그대로 재사용 |
| 신규 파일 (예: `embedded_device/apriltag_control.py`) | 추가 | 로컬 브로커 접속, `robot/control/apriltag` 구독, pose→drive 변환, `_apply_drive("AUTO", ...)` 호출, §5의 stale/서행/정지 워치독 |
| `embedded_device/orincar_node.py` | 수정(소규모) | 신규 소비자를 백그라운드 태스크로 기동하는 줄 추가 |
| `embedded_device/config.example.json` | 추가(필드) | 로컬 브로커 접속 정보(호스트/포트, 기본 `192.168.10.1:1883` 또는 `127.0.0.1:1883`), 모드 복귀 임계값 |
| `embedded_device/topics.json` | 변경 없음 (`cmd_drive`/`cmd_estop` 그대로) | 텔레메트리 payload에 필드 추가되므로 §9 참고, `version` 올리는 것 권장 |

백엔드·프론트 코드는 **건드릴 게 없다.**

---

## 9. 텔레메트리에 모드 필드 추가

프론트가 지금 로봇이 자율주행 중인지 조종 중인지 보여주려면 `mode`가 텔레메트리에
실려야 한다. 기존 payload에 필드 하나만 추가:

```json
{
  "t": "state",
  "mode": "AUTO",
  "estop": false,
  "watchdog_tripped": false,
  "last_cmd_age_ms": 48,
  "throttle": 0.6,
  "steer": -0.35,
  "video_fps": 29.4,
  "upload_queue": 3
}
```

`topics.json`은 "토픽을 바꿀 때는 `version`을 올린다"는 규칙이 있으니(파일 상단
`conventions`), payload 필드 추가도 프론트·백엔드에 공지하고 `version`을 올리는 걸
권장한다.

---

## 10. 임베디드팀이 직접 정해야 하는 것 🔴

| # | 항목 |
|---|---|
| 1 | MANUAL → AUTO 모드 복귀 임계값 실측치 (§5) |
| 2 | AprilTag pose → `(throttle, steer)` 변환 계수 (비례 게인 등, §6) |
| 3 | AUTO "서행" 전환 시 실제 감속 비율 (§5) |
| 4 | 레거시 MQTT `cmd_drive` 병행 여부 — `DRIVE_DATACHANNEL_SPEC.md` §7 항목1과 동일한 미결 사항, 이 문서로 새로 생긴 게 아니라 여전히 열려있음 |

---

## 11. 체크리스트

- [ ] `state.mode` 필드 추가, 기본값 `AUTO`
- [ ] `_apply_drive()` 단일 중재점으로 리팩터 (§7)
- [ ] 기존 `_handle_drive()`를 `_apply_drive("MANUAL", ...)` 호출로 교체
- [ ] MANUAL → AUTO 복귀 워치독 추가 (기존 모터 정지 워치독과는 별도 임계값)
- [ ] AprilTag pose 소비자 신규 작성 — 로컬 브로커 접속, stale/서행/정지 규칙 (§5, §6)
- [ ] pose → drive 변환 로직 작성 및 튜닝
- [ ] `_apply_drive("AUTO", ...)` 연결
- [ ] estop이 모드 무관하게 최우선인 것 유지 확인 (기존 동작 그대로, 회귀 없는지만 확인)
- [ ] 텔레메트리 payload에 `mode` 필드 추가, `topics.json` version 갱신 + 프론트/백엔드 공지
- [ ] 레거시 `cmd_drive` 처리 방향 결정 (병행 시 반드시 `_apply_drive` 경유)
