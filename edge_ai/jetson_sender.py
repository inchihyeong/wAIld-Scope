"""
젯슨 → 파이 전송 클라이언트 (젯슨에서 실행)

동물 감지 결과를 파이의 수신 서버로 보낸다.
파이가 꺼져 있거나 재부팅 중이어도 이벤트를 잃지 않도록 로컬 스풀을 둔다.

의존성: pip install aiohttp   (인증서 불필요 — 파이까지는 사설 링크)

사용법 (추론 파이프라인에 끼워넣기):

    import jetson_sender as sender

    # 프로그램 시작 시 한 번
    sender.start_background()

    # 동물이 감지될 때마다 — 즉시 반환하므로 추론 루프를 막지 않는다
    sender.submit(jpeg_bytes, confidence=0.803)

단독 테스트:
    python3 jetson_sender.py            더미 이미지 1건 전송
    python3 jetson_sender.py --drain    스풀만 비우기
"""

import asyncio
import json
import logging
import os
import shutil
import sys
import threading
import time
import uuid
from datetime import datetime, timezone

import aiohttp

log = logging.getLogger("jetson.sender")

# ---------------------------------------------------------------------------
# 설정
# ---------------------------------------------------------------------------
# 파이의 주소. 이더넷 직결 대역은 192.168.50.0/24 — Pi 192.168.50.1 / 젯슨 192.168.50.2 다
# (내부 통신 명세 초안의 192.168.10.x 는 실제 구성과 달라 폐기). 링크가 아직 안 올라온
# 상태에서는 WiFi 주소로 붙을 수 있게 PI_HOST 환경변수로 덮어쓴다.
PI_HOST = os.environ.get("PI_HOST", "192.168.50.1")
PI_PORT = int(os.environ.get("PI_PORT", "8080"))
# collector 계약(§1)과 동일한 경로. Pi 는 젯슨이 보낸 이 multipart 요청을 그대로
# collector(POST /v1/detection-events)로 릴레이한다. Pi 가 다른 수신 경로를 쓰면
# INGEST_PATH 로 덮어쓴다.
INGEST_PATH = os.environ.get("INGEST_PATH", "/v1/detection-events")
INGEST_URL = f"http://{PI_HOST}:{PI_PORT}{INGEST_PATH}"
HEALTH_URL = f"http://{PI_HOST}:{PI_PORT}/healthz"

SHARED_SECRET = os.environ.get("INGEST_SECRET", "")   # 파이의 INGEST_SECRET 과 동일

# collector 에 등록된 촬영 주체(젯슨) ID. 이 값이 robots.device_id 매핑과 일치하지 않으면
# collector 가 DEVICE_NOT_REGISTERED 로 거부한다. 파이프라인과 공유하려면 config.DEVICE_ID
# 와 같게 맞춘다(둘 다 DEVICE_ID 환경변수로 덮어쓸 수 있다).
DEVICE_ID = os.environ.get("DEVICE_ID", "JIRI-CAM-01")

SPOOL_DIR = os.environ.get("SPOOL_DIR", "/var/lib/waildscope/spool")

SEND_TIMEOUT = 15.0
BACKOFF_BASE = 2.0
BACKOFF_MAX = 60.0
IDLE_SLEEP = 3.0
MAX_SPOOL_FILES = 20000     # 이보다 쌓이면 가장 오래된 것부터 버린다

# 이보다 오래된 `.tmp` 는 submit() 이 쓰는 중일 리가 없다고 본다. submit() 의 쓰기는
# 이미지 한 장 + 작은 JSON 이라 밀리초 단위로 끝나므로 60초는 충분히 넉넉하다.
# 넉넉하게 잡는 쪽이 안전하다 — 짧게 잡으면 쓰는 중인 디렉터리를 건드릴 수 있다.
ORPHAN_TMP_AGE_S = 60.0


# ---------------------------------------------------------------------------
# event_id — 젯슨이 만든다
# ---------------------------------------------------------------------------
def now_rfc3339() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def make_event_id(captured_at: str, device_id: str = DEVICE_ID) -> str:
    """
    UUIDv5 (결정론적). device_id + captured_at 이 같으면 항상 같은 ID 가 나온다.

    감지를 실제로 수행한 젯슨이 ID 를 만드는 것이 맞다. 파이가 만들면
    젯슨의 재전송과 ID 가 어긋나 같은 이미지가 서버에 두 번 저장된다.
    파이의 collector.py 와 같은 규칙을 쓰므로 어느 쪽에서 만들어도 값이 같다.

    한 트랙에서 여러 대표 이미지를 보낼 때는 captured_at 을 밀리초까지 넘겨서
    이미지마다 다른 event_id 가 나오게 한다(같은 초에 몰리면 ID 가 충돌해 뒤 이미지가
    중복으로 버려진다).
    """
    return str(uuid.uuid5(uuid.NAMESPACE_URL,
                          f"urn:waildscope:{device_id}:{captured_at}"))


# ---------------------------------------------------------------------------
# 스풀 적재 — 추론 루프에서 호출. 네트워크를 기다리지 않는다.
# ---------------------------------------------------------------------------
def submit(
    image_bytes: bytes,
    *,
    confidence: float,
    device_id: str | None = None,
    temperature_c: float | None = None,
    humidity_percent: float | None = None,
    latitude: float | None = None,
    longitude: float | None = None,
    captured_at: str | None = None,
    event_id: str | None = None,
    first_seen_at: str | None = None,
    last_seen_at: str | None = None,
    duration_ms: int | None = None,
) -> str:
    """first_seen_at/last_seen_at/duration_ms 는 **트랙 단위** 값이라 한 트랙에서 나온
    여러 이미지가 같은 값을 공유한다. event_id 계산에는 들어가지 않으므로(device_id +
    captured_at 만 쓴다) 이 필드를 붙여도 멱등성은 그대로다.
    """
    os.makedirs(SPOOL_DIR, exist_ok=True)
    device_id = device_id or DEVICE_ID
    captured_at = captured_at or now_rfc3339()
    event_id = event_id or make_event_id(captured_at, device_id)

    target = os.path.join(SPOOL_DIR, event_id)
    if os.path.exists(target):
        return event_id          # 같은 event_id — 첫 건만 남긴다(재전송/중복 방지)

    # 임시 디렉터리에 다 쓴 뒤 rename. 전송 스레드가 쓰는 중인 파일을
    # 집어가는 것을 막기 위한 원자적 처리.
    tmp = target + ".tmp"
    os.makedirs(tmp, exist_ok=True)

    with open(os.path.join(tmp, "image.jpg"), "wb") as f:
        f.write(image_bytes)
        f.flush()
        os.fsync(f.fileno())

    meta = {
        "event_id": event_id,
        "device_id": device_id,
        "captured_at": captured_at,
        "detection_confidence": round(float(confidence), 3),
        "attempts": 0,
        "next_attempt_at": 0.0,
    }
    for k, v in (("temperature_c", temperature_c),
                 ("humidity_percent", humidity_percent),
                 ("latitude", latitude),
                 ("longitude", longitude),
                 ("first_seen_at", first_seen_at),
                 ("last_seen_at", last_seen_at),
                 ("duration_ms", duration_ms)):
        if v is not None:
            meta[k] = v

    with open(os.path.join(tmp, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False)
        f.flush()
        os.fsync(f.fileno())

    os.rename(tmp, target)
    log.info("스풀 적재 %s (conf=%.3f)", event_id, confidence)
    _trim_spool()
    return event_id


def _trim_spool() -> None:
    """스풀이 넘치면 가장 오래된 것부터 버린다. 디스크가 꽉 차는 것이 더 위험하다."""
    try:
        names = [n for n in os.listdir(SPOOL_DIR) if not n.endswith(".tmp")]
        if len(names) <= MAX_SPOOL_FILES:
            return
        paths = sorted(
            (os.path.join(SPOOL_DIR, n) for n in names),
            key=lambda p: os.path.getmtime(p),
        )
        for p in paths[: len(names) - MAX_SPOOL_FILES]:
            shutil.rmtree(p, ignore_errors=True)
            log.warning("스풀 초과 — 폐기 %s", os.path.basename(p))
    except Exception:
        pass


def recover_orphan_tmp() -> tuple[int, int]:
    """크래시로 남은 `.tmp` 디렉터리를 살리거나 지운다. 반환값: (복구, 폐기).

    submit() 은 `<event_id>.tmp` 에 다 쓴 뒤 `<event_id>` 로 rename 한다. 그 사이에
    프로세스가 죽으면 `.tmp` 가 남는데, `_pending()` 도 `_trim_spool()` 도 `.tmp` 를
    건너뛰므로 **전송도 정리도 되지 않고 영원히 방치된다.** 실제로 젯슨에서 8/5·8/6자
    고아 2건이 발견됐다(conf 0.962 짜리 관측이 통째로 유실).

    image.jpg 와 meta.json 이 둘 다 있으면 쓰기는 끝나고 rename 만 못 한 것이므로
    rename 해서 살린다 — 스풀의 존재 이유가 "죽어도 잃지 않는 것"이라 버리면 안 된다.
    한쪽이라도 없으면 쓰는 도중에 죽은 것이라 복구할 수 없으니 지운다.

    ORPHAN_TMP_AGE_S 보다 최근에 손댄 것은 지금 submit() 이 쓰는 중일 수 있으므로
    건드리지 않는다. 이 함수는 전송 루프 시작 시 한 번만 돈다 — 고아는 프로세스가
    죽어야 생기고, 그러면 어차피 재시작을 거치기 때문이다.
    """
    recovered = failed = 0
    if not os.path.isdir(SPOOL_DIR):
        return (0, 0)
    now = time.time()
    for name in sorted(os.listdir(SPOOL_DIR)):
        if not name.endswith(".tmp"):
            continue
        tmp = os.path.join(SPOOL_DIR, name)
        if not os.path.isdir(tmp):
            continue
        try:
            if now - os.path.getmtime(tmp) < ORPHAN_TMP_AGE_S:
                continue

            complete = all(os.path.exists(os.path.join(tmp, f))
                           for f in ("image.jpg", "meta.json"))
            target = tmp[: -len(".tmp")]

            if not complete:
                shutil.rmtree(tmp, ignore_errors=True)
                failed += 1
                log.warning("불완전한 스풀 고아 폐기 %s", name)
            elif os.path.exists(target):
                # 같은 event_id 가 이미 정식으로 있다 — 그쪽이 정답이므로 tmp 를 버린다.
                shutil.rmtree(tmp, ignore_errors=True)
                failed += 1
                log.info("중복 스풀 고아 폐기 %s (정식 항목 있음)", name)
            else:
                os.rename(tmp, target)
                recovered += 1
                log.warning("스풀 고아 복구 %s — 전송 대기열에 넣는다",
                            os.path.basename(target))
        except OSError as exc:
            log.warning("스풀 고아 처리 실패 %s: %s", name, exc)

    if recovered or failed:
        log.info("스풀 고아 정리: 복구 %d건 / 폐기 %d건", recovered, failed)
    return (recovered, failed)


# ---------------------------------------------------------------------------
# 전송
# ---------------------------------------------------------------------------
def _read_meta(d: str) -> dict:
    with open(os.path.join(d, "meta.json"), "r", encoding="utf-8") as f:
        return json.load(f)


def _write_meta(d: str, meta: dict) -> None:
    p = os.path.join(d, "meta.json")
    tmp = p + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, p)


async def send_one(session: aiohttp.ClientSession, event_dir: str) -> str:
    """반환값: done | retry | failed"""
    meta = _read_meta(event_dir)
    with open(os.path.join(event_dir, "image.jpg"), "rb") as f:
        image = f.read()

    form = aiohttp.FormData()
    form.add_field("image", image, filename="animal.jpg",
                   content_type="image/jpeg")
    form.add_field("event_id", meta["event_id"])
    form.add_field("device_id", meta.get("device_id", DEVICE_ID))
    form.add_field("captured_at", meta["captured_at"])
    form.add_field("detection_confidence",
                   f"{meta['detection_confidence']:.3f}")
    for k, fmt in (("temperature_c", "{:.1f}"),
                   ("humidity_percent", "{:.1f}"),
                   ("latitude", "{:.6f}"),
                   ("longitude", "{:.6f}"),
                   # 트랙 시간 3필드. 이전 버전이 적재한 스풀에는 없으므로 meta.get 으로
                   # 확인한 뒤에만 붙인다 — 없으면 예전처럼 안 보내면 그만이다.
                   ("first_seen_at", "{}"),
                   ("last_seen_at", "{}"),
                   # {:.0f} 는 int/float 어느 쪽이 와도 정수 문자열을 낸다. {:d} 는 float 이
                   # 들어오면 ValueError 로 전송 루프를 죽인다.
                   ("duration_ms", "{:.0f}")):
        if meta.get(k) is not None:
            form.add_field(k, fmt.format(meta[k]))

    headers = {"X-Ingest-Secret": SHARED_SECRET} if SHARED_SECRET else {}

    try:
        async with session.post(INGEST_URL, data=form, headers=headers) as resp:
            body = await resp.text()

            if resp.status in (200, 202):
                log.info("전송 완료 %s → %s", meta["event_id"], body[:100])
                return "done"

            # 400/401/413/415 는 요청 자체가 잘못된 것. 재시도해도 안 바뀐다.
            if resp.status in (400, 401, 403, 413, 415, 422):
                log.error("재전송 불가 [%d] %s — %s",
                          resp.status, meta["event_id"], body[:200])
                return "failed"

            # 503 은 파이 큐 포화. 스풀에 두고 기다리는 것이 정답이다.
            log.warning("일시 실패 [%d] %s — %s",
                        resp.status, meta["event_id"], body[:150])
            return "retry"

    except asyncio.TimeoutError:
        log.warning("타임아웃 %s", meta["event_id"])
        return "retry"
    except aiohttp.ClientError as e:
        # 파이가 꺼져 있거나 링크가 끊긴 경우. 정상적인 상황으로 취급한다.
        log.warning("파이 연결 실패 (%s)", type(e).__name__)
        return "retry"


def _pending(loop_time: float) -> list[str]:
    if not os.path.isdir(SPOOL_DIR):
        return []
    out = []
    for name in sorted(os.listdir(SPOOL_DIR)):
        if name.endswith(".tmp"):
            continue
        p = os.path.join(SPOOL_DIR, name)
        if not os.path.isdir(p):
            continue
        try:
            due = _read_meta(p).get("next_attempt_at", 0)
        except Exception:
            continue

        # next_attempt_at 은 monotonic 기준이라 재부팅 시 0 으로 리셋되지만
        # meta.json 은 디스크에 남는다. BACKOFF_MAX 보다 먼 미래를 가리키면
        # 이전 부팅에서 남은 값이므로 즉시 전송 대상으로 삼는다.
        if due - loop_time > BACKOFF_MAX:
            log.info("이전 부팅에서 남은 예약 — 즉시 재시도: %s", name)
            out.append(p)
        elif due <= loop_time:
            out.append(p)
    return out


async def sender_loop(stop_evt: asyncio.Event) -> None:
    os.makedirs(SPOOL_DIR, exist_ok=True)
    # 이전 프로세스가 rename 직전에 죽어 남긴 `.tmp` 를 먼저 살린다. 여기서 하지 않으면
    # 아래 _pending() 이 `.tmp` 를 건너뛰어 영원히 전송되지 않는다.
    recover_orphan_tmp()
    loop = asyncio.get_running_loop()
    timeout = aiohttp.ClientTimeout(total=SEND_TIMEOUT)

    while not stop_evt.is_set():
        batch = _pending(loop.time())
        if not batch:
            try:
                await asyncio.wait_for(stop_evt.wait(), timeout=IDLE_SLEEP)
            except asyncio.TimeoutError:
                pass
            continue

        async with aiohttp.ClientSession(timeout=timeout) as session:
            for d in batch:
                if stop_evt.is_set():
                    break
                result = await send_one(session, d)

                if result == "done":
                    shutil.rmtree(d, ignore_errors=True)
                    continue

                meta = _read_meta(d)
                meta["attempts"] = meta.get("attempts", 0) + 1

                if result == "failed":
                    # 파이가 거부한 요청. 스풀에 무한정 두면 큐를 막으므로 폐기하되
                    # 로그를 크게 남긴다.
                    log.error("폐기 %s (%d회 시도)",
                              meta["event_id"], meta["attempts"])
                    shutil.rmtree(d, ignore_errors=True)
                    continue

                # retry — 횟수 제한을 두지 않는다. 파이는 언젠가 돌아온다.
                wait = min(BACKOFF_BASE * (2 ** min(meta["attempts"] - 1, 6)),
                           BACKOFF_MAX)
                meta["next_attempt_at"] = loop.time() + wait
                _write_meta(d, meta)


# ---------------------------------------------------------------------------
# 백그라운드 스레드로 실행 (추론 프로세스와 같이 돌릴 때)
# ---------------------------------------------------------------------------
_thread = None
_loop = None
_stop = None


def start_background() -> None:
    """추론 코드와 같은 프로세스에서 전송 루프를 별도 스레드로 돌린다."""
    global _thread, _loop, _stop
    if _thread is not None:
        return

    def runner():
        global _loop, _stop
        _loop = asyncio.new_event_loop()
        asyncio.set_event_loop(_loop)
        _stop = asyncio.Event()
        _loop.run_until_complete(sender_loop(_stop))

    _thread = threading.Thread(target=runner, daemon=True, name="jetson-sender")
    _thread.start()
    log.info("전송 스레드 시작 → %s", INGEST_URL)


def spool_depth() -> int:
    try:
        return sum(1 for n in os.listdir(SPOOL_DIR) if not n.endswith(".tmp"))
    except Exception:
        return 0


# ---------------------------------------------------------------------------
# 단독 실행
# ---------------------------------------------------------------------------
if __name__ == "__main__":
    import base64

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)-7s %(message)s",
        datefmt="%H:%M:%S",
    )

    # ---- 데몬 모드: systemd 로 상시 실행 ----
    # 추론 프로세스와 분리되어 스풀만 계속 비운다.
    # 추론 코드가 죽거나 재시작해도 이미 적재된 이벤트는 안전하게 전송된다.
    if "--daemon" in sys.argv:
        import signal as _signal

        log.info("전송 데몬 시작 → %s (스풀 %d건)", INGEST_URL, spool_depth())

        async def daemon():
            stop = asyncio.Event()
            loop = asyncio.get_running_loop()
            for sig in (_signal.SIGINT, _signal.SIGTERM):
                loop.add_signal_handler(sig, stop.set)
            await sender_loop(stop)
            log.info("전송 데몬 종료 (스풀 %d건 남음)", spool_depth())

        asyncio.run(daemon())
        sys.exit(0)

    # ---- 드레인 모드: 스풀을 비우고 종료 ----
    if "--drain" in sys.argv:
        print(f"스풀 {spool_depth()}건 → 전송 시도")

        async def drain():
            stop = asyncio.Event()
            task = asyncio.create_task(sender_loop(stop))
            idle = 0
            while idle < 6:                       # 3초간 변화 없으면 종료
                await asyncio.sleep(0.5)
                if spool_depth() == 0:
                    break
                idle += 1
            stop.set()
            task.cancel()
            print(f"남은 스풀: {spool_depth()}건")

        asyncio.run(drain())
        sys.exit(0)

    # ---- 테스트 모드: 더미 1건 전송 ----
    DUMMY = base64.b64decode(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAoHBwgHBgoICAgLCgoLDhgQDg0NDh0VFhEYIx8l"
        "JCIfIiEmKzcvJik0KSEiMEExNDk7Pj4+JS5ESUM8SDc9Pjv/wAARCAABAAEDASIAAhEBAxEB"
        "/8QAFQABAQAAAAAAAAAAAAAAAAAAAAr/xAAUEAEAAAAAAAAAAAAAAAAAAAAA/8QAFAEBAAAA"
        "AAAAAAAAAAAAAAAAAP/EABQRAQAAAAAAAAAAAAAAAAAAAAD/2gAMAwEAAhEDEQA/AKAA/9k="
    )

    print(f"파이 주소: {INGEST_URL}")
    eid = submit(DUMMY, confidence=0.803)
    print(f"적재됨: {eid}\n스풀: {spool_depth()}건\n전송 시작 (Ctrl+C 로 중단)\n")

    async def once():
        stop = asyncio.Event()
        task = asyncio.create_task(sender_loop(stop))
        for _ in range(20):
            await asyncio.sleep(0.5)
            if spool_depth() == 0:
                print("\n스풀 비움 — 성공")
                break
        stop.set()
        task.cancel()

    try:
        asyncio.run(once())
    except KeyboardInterrupt:
        print("\n중단")
