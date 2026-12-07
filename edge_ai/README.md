# WildScope 엣지 AI (젯슨)

SSAFY 15기 구미 1반 D103팀 · 온디바이스 AI 담당

차량 이동형 플랫폼("탱크")에 실린 Jetson Orin Nano에서 도는 두 파이프라인을 한 폴더로
모은 저장소다.

| 파이프라인 | 하는 일 | 결과물 소비자 |
|---|---|---|
| **YOLO 야생동물 탐지** | 프레임에서 **동물 유무만** 판정하고 대표 이미지를 골라 보낸다 | Pi → 수집서버 → Core AI (종 최종판정·개체 ID는 Core AI 담당) |
| **AprilTag 인식** | 태그의 상대 좌표(x, z, yaw)를 추정해 발행한다 | Pi (실제 주행 제어는 Pi가 수행) |

**둘은 한 프로세스에서 같이 돈다.** 젯슨에 USB 카메라가 하나뿐이고 한 프로세스만 그
장치를 열 수 있어서, `combined_main.py`가 같은 프레임에 둘 다 돌린다. 그래서 systemd
유닛도 하나뿐이다.

```bash
# 실운영 (Pi로 전송) — systemd가 이 명령을 돌린다
python3 combined_main.py --relay
# Pi 없이 검증 (crop을 로컬에 저장만)
python3 combined_main.py
# 녹화 영상으로 검증
python3 combined_main.py --source samples/sample_2.mp4
```

---

## 1. 젯슨 스펙 · 네트워크 상태

### 하드웨어 / 소프트웨어 (2026-08-03 젯슨 터미널 실측)

카탈로그 값이 아니라 `jetson_release`, `free -h`, `df -h`, `tegrastats`, `nvpmodel -q`로
직접 읽은 값이다.

| 항목 | 실측값 | 확인 명령 |
|---|---|---|
| 모델 | NVIDIA Jetson Orin Nano Engineering Reference Developer Kit **Super** | `cat /proc/device-tree/model` |
| P-Number / 모듈 | `p3767-0005` / Jetson Orin Nano (Developer kit) | `jetson_release` |
| CPU | ARM Cortex-A78AE 6코어, 115.2MHz ~ **1728MHz** | `lscpu` |
| 메모리 | **7.4GiB** 통합메모리 (CPU·GPU 공유) | `free -h` |
| 스왑 | 3.7GiB | `free -h` |
| 전력 모드 | **25W** (nvpmodel mode 1) | `nvpmodel -q` |
| L4T | **36.4.7** (R36 rev 4.7, 2025-09-18 빌드) | `cat /etc/nv_tegra_release` |
| OS | Ubuntu **22.04.5** LTS (Jammy), 커널 `5.15.148-tegra` | `cat /etc/os-release` |
| CUDA | **12.6.68** | `jetson_release` |
| TensorRT | **10.3.0.30** | `jetson_release` |
| cuDNN / VPI / Vulkan | 1.0 / 3.2.4 / 1.3.204 | `jetson_release` |
| 시스템 OpenCV | 4.8.0 (**CUDA 미지원**) | `jetson_release` |
| 디스크 | `/dev/mmcblk0p1` 57G 중 **18G 여유** (68% 사용) | `df -h /` |

> `jetson_release`가 "Jetpack missing!"을 출력하는데, jetson-stats 4.3.2가 L4T 36.4.7에
> 대응하는 JetPack 버전표를 갖고 있지 않아서 그렇다. L4T R36.4.x는 JetPack 6.2 계열이다.

**유휴 상태 실측** (`tegrastats`, 아무 작업도 안 돌 때):

| 항목 | 값 |
|---|---|
| RAM 사용 | 1129 / 7620 MB |
| GPU 사용률 (GR3D) | 0% |
| CPU 온도 / GPU 온도 | 43.4°C / 43.8°C |
| 전력 (VDD_IN) | 약 3.1W |

파이프라인 실행 중 피크는 아래 [6. 테스트 결과](#6-테스트-결과-자료)의 벤치마크 표 참조.

### 네트워크 (2026-08-04 실측)

| 인터페이스 | 주소 | 상태 |
|---|---|---|
| `enP8p1s0` (Pi 직결, 프로파일 `pi-link`) | **192.168.50.2/24** | 활성, 게이트웨이 없음 (직결 전용) |
| `wlP1p1s0` (SSAFY 와이파이) | **192.168.100.223/24** | 활성, 기본 게이트웨이 192.168.100.1 |
| `docker0` | 172.17.0.1/16 | linkdown (컨테이너는 `--network host`로 돈다) |

| 대상 | 주소 | 연결 확인 결과 |
|---|---|---|
| 라즈베리파이 (유선 직결) | **192.168.50.1** | **정상** — RTT 0.40ms, `/healthz` 200, mosquitto 1883 열림 |
| 라즈베리파이 (와이파이, 예비) | 192.168.100.224 | 정상 — RTT 3.7ms |

직결 링크가 데이터 경로다. 와이파이는 예비이자 개발용 접속 경로이고, 직결이 끊겼을 때만
`PI_HOST=192.168.100.224`로 덮어써서 쓴다. 직결 프로파일에는 게이트웨이를 주지 않는다 —
주면 기본 경로가 Pi 쪽으로 넘어가 젯슨의 인터넷이 끊긴다.

Pi가 꺼져 있어도 파이프라인은 정상 동작한다 — 전송 실패분은 디스크 스풀에 쌓였다가
Pi가 돌아오면 자동으로 재전송된다([5. 데이터 연결 흐름](#5-젯슨--라즈베리파이-데이터-연결-흐름) 참조).

**Pi 주소가 바뀌면 코드가 아니라 환경변수 `PI_HOST` 하나만 고친다.** 야생동물 파이프라인의
detection-event 전송과 AprilTag의 MQTT 발행이 같은 변수를 본다.

### 카메라

| 항목 | 값 |
|---|---|
| 모델 | Logitech Brio 100 (USB) |
| 캘리브레이션 | 완료 (2026-07-30, 체스보드 9x6 14장, 재투영 RMS **0.46px**) |
| 내부 파라미터 | fx=1955.80, fy=1950.86, cx=956.30, cy=543.60 @ 1920x1080 |
| 장치 노드 | `/dev/video0` (영상), `/dev/video1` (메타데이터 — 별도 스트림 아님) |
| 고정 심링크 | **`/dev/wildscope-cam` → 영상 노드** (udev가 만든다. 아래 [7.1 udev](#71-카메라를-꽂으면-바로-뜬다-udev)) |
| USB ID | `046d:094c` Logitech Brio 100 |
| 연결 상태 | **연결 확인 완료** (2026-08-03) |

**연결 검증 결과 (2026-08-03)**

| 확인 항목 | 결과 |
|---|---|
| 장치 인식 | `/dev/video0` 존재, `uvcvideo` 드라이버, Card type `Brio 100` |
| 지원 포맷 | `YUYV`, `MJPG` — MJPG 1920×1080 지원 확인 |
| 실제 협상 결과 | **1920×1080 MJPG** (config 기대값과 일치) |
| 프레임 캡처 | 90프레임 연속 캡처 성공, shape `(1080, 1920, 3)` |
| 영상 유효성 | 밝기 평균 126.1 / 표준편차 48.1 — 단색·무신호 프레임 **0건** |
| 파이프라인 실행 | 두 파이프라인 동시 실행 869프레임 연속 처리 (6.4 참조) |

> MJPG 협상이 특히 중요하다. 백엔드를 V4L2로 명시하지 않으면 OpenCV가 GStreamer를
> 잡는데, GStreamer는 `CAP_PROP_FOURCC`를 무시해 무압축으로 협상되고 **5fps로 떨어진다**.
> `apriltag_nav/camera.py`의 `open_capture()`가 이 순서를 처리하므로 두 파이프라인 모두
> 그 함수로 카메라를 연다.

카메라를 뽑아도 systemd 유닛이 죽지 않는다. 다시 꽂는 순간 udev가 서비스를 띄우고,
udev가 안 먹어도 10초 간격 재시도가 받아낸다(아래 [7. 부팅 자동 시작](#7-부팅-자동-시작-systemd) 참조).

---

## 2. 사용 YOLO 모델

| 항목 | 값 |
|---|---|
| 모델 | **MegaDetector V6 / MDV6-yolov10-c** (compact) |
| 역할 | **동물 유무 이진 판정 전용.** 종 분류·개체 ID는 하지 않는다 (Core AI 담당) |
| 클래스 | `{0: animal, 1: person, 2: vehicle}` — 파이프라인은 **0(animal)만** 사용 |
| 파라미터 수 | 2.3M |
| 배포 형식 | TensorRT 엔진 `MDV6-yolov10-c.engine` (7.4MB) |
| 추론 해상도 | `imgsz=640` |
| **프레임 단위 컷오프 (운영)** | **`TRACK_CONF=0.40`** — 이 값 미만은 박스 자체가 생기지 않는다 |
| NMS IoU | 0.50 |
| **track 평균 신뢰도 하한** | **`MIN_TRACK_AVG_CONF=0.65`** — 전송 여부를 가르는 최종 게이트. 아래 [3.1 오탐 필터](#31-오탐-필터-track-평균-신뢰도) 참조 |
| 추적기 | ByteTrack (`bytetrack.yaml`) |
| (`CONF_THRES=0.25`) | **운영 경로에는 쓰이지 않는다.** 아래 참조 |

> **`CONF_THRES=0.25`는 운영 임계값이 아니다.** 이 표는 원래 0.25를 "탐지 임계값"으로
> 적어 운영 컷오프처럼 읽혔는데, 사실이 아니다. 0.25를 쓰는 코드는
> `pipeline/detector.py`의 `AnimalDetector.detect()`(`model.predict()` 경로) 하나뿐이고,
> 이를 부르는 곳은 그 모듈의 단독 테스트와 옛 도구 `tools/live_detect_stream.py`뿐이다.
> 운영 진입점 `combined_main.py`와 `pipeline/main.py`는 `AnimalDetector`를 아예 쓰지 않고
> `pipeline/tracker.py`의 `track_frame()`만 부르며, 거기에는 `conf=TRACK_CONF`(0.40)가
> 들어간다. **실운영에서 프레임 단위로 적용되는 값은 0.40이다.**

**왜 c인가**: 같은 영상으로 c(640)와 e(1280)를 비교한 결과, c가 14.56fps / e가 5.27fps로
c가 2.8배 빨랐고, 탐지 프레임 수는 오히려 c가 약간 많았다(447 vs 426). 25W Orin Nano에서
준실시간 처리가 목표라면 c가 명확히 유리하다. 근거와 한계는
[`benchmark/RESULTS.md`](benchmark/RESULTS.md)에 전부 적어뒀다.

### 모델 준비

엔진 파일은 용량 때문에 git에 넣지 않았다(`.gitignore`). `.pt`를 구해서 **컨테이너 안에서**
엔진을 만든다. 약 8분 걸린다.

```bash
docker run --rm --runtime nvidia --user 1000:1000 \
  -e YOLO_CONFIG_DIR=/tmp -e HOME=/tmp \
  -v "$PWD":/workspace -w /workspace wildscope:latest \
  python3 -c "from ultralytics import YOLO; \
              YOLO('MDV6-yolov10-c.pt').export(format='engine', half=True, imgsz=640, device=0)"
```

> **호스트의 `trtexec`를 쓰지 말 것.** 호스트 TensorRT는 **10.3.0**인데 컨테이너는
> **10.7.0**이라 버전이 어긋난다. 파이프라인은 컨테이너 안에서 도니 엔진도 컨테이너
> 안에서 만들어야 한다.
>
> **엔진은 장비·TensorRT 버전에 묶인다.** 다른 젯슨이나 다른 TRT에서 만든 엔진을 쓰면
> `Using an engine plan file across different models of devices is not recommended`
> 경고가 뜬다. 새 장비에서는 반드시 다시 빌드할 것.

`.pt`가 없으면 `.onnx`에서도 만들 수 있지만, **`.pt` 경로를 권한다.** Ultralytics가
클래스명·imgsz 같은 메타데이터를 엔진에 함께 넣어준다.

---

## 3. YOLO 야생동물 탐지 파이프라인

### 처리 단계

| Phase | 모듈 | 하는 일 |
|---|---|---|
| 1 | `pipeline/camera.py` | 카메라 열기 · 끊기면 자동 재연결 |
| 2+3 | `pipeline/tracker.py`의 `track_frame()` | TensorRT 추론(`conf=TRACK_CONF=0.40`) + animal 클래스만 통과 + 프레임 1% 미만 객체 제외 + ByteTrack 추적을 **한 호출로** 처리 |
| 3 | `pipeline/tracker.py`의 `TrackManager` | track 상태머신. **연속 미탐지 55프레임(≈5초)이면 세션 종료**(3.3). 유효 프레임 3장·0.2초·평균 신뢰도 0.65 미만 track은 오탐으로 버림 (3.1) |
| 4 | `pipeline/cropper.py` | bbox 10% 여백 → 최소 128px → 224x224 패딩 리사이즈 → JPEG q90 |
| 5 | `pipeline/quality.py` | 품질 점수로 대표 이미지 선별 (선명도·크기·완전성 − 경계접촉·가림), pHash 중복 제거. **현재 track당 1장** (`MAX_REP_IMAGES=1`, 아래 3.2) |
| 6 | `pipeline/http_sender.py` + `jetson_sender.py` | 대표 이미지를 detection-event로 스풀 적재 → 백그라운드 전송 |

> **Phase 2와 3은 운영 경로에서 분리돼 있지 않다.** 이 표는 원래 Phase 2를
> `pipeline/detector.py`로 적어뒀는데, 그 모듈의 `AnimalDetector`(= `model.predict()`,
> `CONF_THRES=0.25`)는 **운영 경로에서 호출되지 않는다** — 단독 테스트와 옛 도구
> `tools/live_detect_stream.py`만 쓴다. `combined_main.py`는 `track_frame()` 하나만
> 부르고, 추론·클래스 필터·크기 필터·추적이 그 안에서 함께 일어난다.
> `detector.py`가 운영에 기여하는 것은 `Detection` 데이터클래스뿐이다.

**track 단위로 동작한다.** 프레임마다 crop 후보를 쌓아두고, track이 끝나는 시점에
그 track 전체에서 가장 좋은 이미지를 골라 보낸다. 같은 개체를 매 프레임 보내지
않기 위한 구조다.

### 3.1 오탐 필터 — track 평균 신뢰도

track이 전송 대상이 되려면 세 조건을 **모두** 만족해야 한다
(`pipeline/tracker.py`의 `Track.reject_reason()`):

| 조건 | 값 | 무엇을 막는가 |
|---|---|---|
| 최소 유효 프레임 | `MIN_VALID_FRAMES=3` | 한두 프레임 반짝하는 단발성 오탐 |
| 최소 지속시간 | `MIN_TRACK_DURATION_S=0.2` | 같음 |
| **track 평균 신뢰도** | **`MIN_TRACK_AVG_CONF=0.65`** | **오래 지속되지만 확신이 낮은 오탐** |

**세 번째가 왜 필요한가 (2026-08-05 젯슨 실측).** 실내에서 미니 선풍기 앞망·천장 타일·
바닥의 무늬 있는 가방이 `animal`로 잡혀 detection-event로 전송됐다. 앞의 두 조건으로는
막히지 않는다 — **오탐이 오히려 더 길었다**(75프레임 9.51초, 85프레임 7.41초).

임계값을 올리는 방식은 답이 아니다. 운영 경로의 프레임 단위 임계값은 `TRACK_CONF`(0.40)
하나뿐인데(`CONF_THRES`는 여기 관여하지 않는다 — 위 3절 주석 참조), 이걸 올리면
ByteTrack의 track 연결까지 끊겨 긴 track이 토막나고, 실제 동물도 프레임별로는 0.4~0.6
구간을 자주 지난다. 반면 **track 평균**으로 보면 두 군집이 갈린다:

| 구분 | track 평균 신뢰도 |
|---|---|
| 실제 동물 (전송된 track, sample_1~3) | 0.799 / 0.847 / 0.856 / 0.920 / 0.940 |
| 오탐 (선풍기·천장·가방, 젯슨 실측) | 0.424 / 0.497 / 0.519 / 0.523 / 0.571 / 0.647 |

0.65는 이 간격(0.647 ↔ 0.799)의 거의 중앙이다 — 한쪽에 붙이지 않은 최대 마진 지점이다.

**검증 결과**

| 항목 | 결과 |
|---|---|
| 실서비스 12분 (실내, 선풍기·천장) | 기존 필터로 **6건 전송됐을 것 → 0건**. 스풀 전 구간 0건 유지 |
| 실제 동물 영상 3편 회귀 | 전송 track 6건 → **5건**, 이미지 28장 → 25장. **3편 모두 여전히 동물을 보고** |
| 재현율 대가 | `sample_3` id=27(4프레임·0.37초·avg 0.493) 1건 상실 — 스치듯 지나간 관측. 같은 영상의 다른 track 3건이 남아 장면 자체는 계속 보고된다 |

**한계.** 이 게이트는 "확신이 낮은 오탐"을 막는다. **확신이 높은 오탐은 막지 못한다** —
노트북 화면에 띄운 선명한 코끼리 사진은 0.87로 잡히고 통과한다. 모델이 "동물 그림"과
"동물"을 구분하지 않기 때문이고, 야외 운영에서는 해당되지 않는 시험 환경 특유의 조건이다.

원거리·저조도에서 놓치는 관측이 늘면 `MIN_TRACK_AVG_CONF`를 낮춘다 — 오탐과 재현율을
맞바꾸는 손잡이다. 환경변수로 덮어쓸 수 있다(유닛의 `Environment=` 줄).

### 3.2 `MAX_REP_IMAGES=1` — 관측 쪼개짐 회피용 임시값

`pipeline/config.py`의 `MAX_REP_IMAGES`를 **5 → 1로 낮췄다(2026-08-06)**. 임시 조치이고
근본 수정 후 5로 되돌린다.

**왜.** 대표 이미지 1장이 detection-event 1건이다(`http_sender.py`가 이미지마다
`sender.submit()`을 부른다). track 하나에서 5장을 뽑으면 같은 개체 한 번의 관측이 화면에
5건으로 갈라져 보인다. 1로 낮추면 track 1건 = 이벤트 1건이 된다.

**혼동 주의 — 비슷한 이름의 상수가 둘이다.**

| 상수 | 값 | 뜻 | 쓰는 곳 |
|---|:--:|---|---|
| `MAX_REP_IMAGES` | **1** | 품질 선별에서 **몇 장을 뽑을지** | `quality.py:173` |
| `MAX_IMAGES_PER_TRACK` | 5 | 관측 1건에 **몇 장까지 담을지** 상한 (명세 §5.2) | `http_sender.py:50`, `sender.py:193` |

낮춰야 하는 쪽은 **`MAX_REP_IMAGES`**다. `MAX_IMAGES_PER_TRACK`은 뽑힌 목록을 자르는
상한일 뿐이라, 이쪽만 1로 바꾸면 품질 모듈은 여전히 5장을 뽑고 4장이 조용히 버려진다.

### 3.3 세션(track) 유지 — `MAX_LOST_FRAMES=55` (≈5초)

**이미지는 실시간으로 나가지 않는다. track이 끝나는 순간에 한 번 나간다.** 동물이 화면에
머무는 동안에는 crop 후보만 메모리에 쌓이고, 전송 판단은 종료 시점에 한 번 일어난다.

| 상황 | 동작 |
|---|---|
| 이번 프레임에 잡힘 | `lost_frames = 0`으로 리셋, 상태 `TRACKING` |
| 안 잡힘 | `lost_frames += 1`, 상태 `TEMP_LOST` — **세션은 살아있다** |
| `lost_frames > MAX_LOST_FRAMES` | 상태 `ENDED` → 이때 비로소 전송 게이트로 내려간다 |
| 프로세스 종료 | `end_all()`로 살아있는 track 전부 강제 종료 후 처리 |

**2026-08-06에 30프레임(≈2.2초) → 55프레임(≈5초)으로 늘렸다.** 동물이 잠깐 가려지거나
탐지가 몇 프레임 끊겨도 같은 관측으로 이어붙이기 위함이다.

> ⚠️ **이 값은 프레임 수지 시간이 아니다.** 55 = 5.0초 × **11.1fps**이고, 11.1fps는
> **미리보기를 보고 있는 상태**의 실측이다(track 로그에서 역산: track 59가 3305프레임 /
> 298.78초 = 11.06, track 51 = 11.36, track 47 = 11.15). 시연은 항상 화면을 켜놓고 하므로
> 이 조건을 기준으로 삼는다.
>
> **6.4의 13.8fps를 쓰면 안 된다** — 그건 관전자가 없을 때 잰 값이다. 관전자가 붙으면
> 주석 그리기 + JPEG 인코딩이 얹혀 11fps로 떨어진다. 관전자가 없으면 55프레임이 4.0초로
> 줄고, YOLO 단독(`--no-apriltag`)은 29fps라 1.9초밖에 안 된다.

**`track_buffer`가 같이 움직여야 한다.** ByteTrack도 자기 타임아웃(`track_buffer`)으로
track_id를 관리한다. 이게 `MAX_LOST_FRAMES`보다 짧으면 **ByteTrack이 먼저 id를 버리고**
물체가 다시 잡힐 때 새 id를 발급하므로, 세션 유지를 아무리 늘려도 소용이 없다.

ultralytics 기본 `bytetrack.yaml`은 `track_buffer: 30`(실측 11.1fps에서 2.7초) 고정이라
5초와 어긋났다. 실제로 그 상태에서 **가만히 있는 인형 하나가 6분 동안 track 5개
(47/51/57/59/63)를 만들고 detection-event 4건을 보냈다.** 그래서 설정 파일을 저장소에 두지
않고 `tracker.tracker_config_path()`가 `config.py` 값에서 생성한다 — yaml을 손으로 두면
한쪽만 고치고 다른 쪽을 잊는 일이 반드시 생긴다.

> **`new_track_thresh`는 올리려다 기각했다.** 1프레임짜리 쓰레기 track(avg 0.407 / 0.432 /
> 0.492)을 줄이려고 0.25 → 0.55를 시도했는데, `sample_1.mp4` A/B에서 `track 16`(13프레임,
> **avg 0.768**, 유효 판정)이 통째로 사라졌다. 첫 탐지가 0.55에 못 미쳐 track이 시작조차
> 되지 않은 것이다. "평균 0.65 게이트가 어차피 거르니 공짜"라는 판단이 틀렸다 — track은
> 낮은 신뢰도로 시작해 평균이 높아질 수 있다. 쓰레기 track은 `MIN_VALID_FRAMES`(3)에 걸려
> 어차피 전송되지 않으므로, 로그 소음과 실제 관측을 맞바꿀 이유가 없다.

부수 효과로 **전송이 그만큼 늦어진다.** 동물이 40초 머물면 그 40초 내내 아무것도 안 가고,
사라진 뒤 약 5초 후에 이벤트 1건이 나간다. 시연에서 "왜 안 올라오지" 싶을 때 먼저
의심할 지점이다.

track_id는 세션 한정이다. 5초를 넘겨 사라졌다 다시 들어오면 **새 ID = 새 이벤트**가 된다.
장기 재식별(Re-ID)은 젯슨이 하지 않는다(Core AI 영역).

### 출력물

| 산출물 | 위치 | 설명 |
|---|---|---|
| detection-event | `spool/detection-events/<event_id>/` | `image.jpg` + `meta.json`. 전송 성공하면 삭제된다 |
| `event_id` | UUIDv5 (결정론적) | `device_id` + `captured_at`(밀리초)에서 유도 — 재전송해도 서버에 중복 저장되지 않는다 |
| crop 이미지 | 224x224 JPEG q90 | 대표 이미지 |
| (검증 모드) crop | `pipeline/mock_crops/` | `--relay` 없이 돌릴 때 로컬 저장 |

detection-event 한 건의 필드:

| 필드 | 만드는 주체 |
|---|---|
| `image` (JPEG) | 젯슨 |
| `event_id` | 젯슨 |
| `device_id` | 젯슨 (`DEVICE_ID` 환경변수) |
| `captured_at` | 젯슨 (ISO 8601, 밀리초) |
| `detection_confidence` | 젯슨 |
| `first_seen_at`, `last_seen_at`, `duration_ms` | 젯슨 (track 단위 값 — 2026-08-06 추가). **Pi가 아직 받지 않아 버려진다**, 5.1 참조 |
| `temperature_c`, `humidity_percent`, `latitude`, `longitude` | **Pi가 자기 센서에서 주입** |

### 정차 게이팅은 제거됐다

예전에는 Pi의 차량 상태 신호를 받아 **정차 중에만** YOLO를 돌렸다. 이 게이팅은 제거했고,
지금은 **정차·주행과 무관하게 항상** 추론한다. 이동형 플랫폼에서 주행 중 관측을 놓치는
손실이 주행 중 헛도는 연산 비용보다 크다는 판단이다.

---

## 4. AprilTag 인식 파이프라인

주행용 위치추정 결과물을 만드는 데까지만 관여한다. **주행 판단(정지 거리·조향량)은 하지
않는다** — Pi의 몫이다.

| 항목 | 값 |
|---|---|
| 태그 패밀리 | `tag36h11` |
| 태그 크기 | 0.144m (검은 테두리 바깥 한 변. 인쇄물 전체 18cm 기준) |
| 탐지기 스레드 | 6 (Orin Nano 6코어) |
| `QUAD_DECIMATE` | 3.0 — 젯슨 실측 1080p: 1.0=64.7ms / 2.0=30.7ms / **3.0=12.3ms** / 4.0=9.7ms |
| 유효 거리 상한 | 10m (초과하면 `pose_valid=false`) |
| 오인식 필터 | `MIN_DECISION_MARGIN=25.0` — 실측상 정상 태그는 100 내외, 벽·문틀 오인식은 0.24 |

### 출력물

**태그 관측** — MQTT `robot/edge/apriltag`, QoS 0, 검출 루프마다 발행
(젯슨→파이 AprilTag 계약. 수신 구현은 Pi의 `pi/apriltag_receiver.py`):

```json
{"seq": 1234, "ts": 1754185635.12,
 "tags": [{"id": 3, "cx": 318.2, "cy": 240.5, "tx": -0.0421, "ty": -0.01, "tz": 1.2043,
           "bearing": -2.003, "yaw": -3.512, "decision_margin": 42.1}]}
```

- `tz` = 카메라 광축 방향 거리(m), `tx`/`ty` = 좌우·상하 오프셋(m, +면 오른쪽·아래)
- **`bearing`(태그가 어느 쪽에 있는가 → 조향)과 `yaw`(태그 평면 기울기 → 정면 정렬)는
  다른 값이다.** 바꿔 보내면 도킹이 정렬되지 않으면서 에러도 안 난다.
- **검출된 태그를 전부 보낸다.** 어느 것을 따라갈지는 임무 맥락을 아는 Pi가 고른다.
- **미검출 프레임도 반드시 발행한다** (`"tags": []`). 침묵은 "태그 없음"이 아니라
  "젯슨 죽음"을 뜻하고, Pi는 0.3초 이상 미수신을 정지·코스팅으로 처리한다.
- pose를 못 구한 태그는 `tz`·`bearing`·`yaw` 키를 생략한다 — `null`/`0`으로 채우면
  받는 쪽이 깨지거나 "거리 0 = 도착"으로 오해한다.

**헬스체크** — MQTT `robot/edge/status`, 5초 주기: `{"uptime_s", "fps", "queue_depth", "timestamp"}`

**디버그 좌표 JSONL** — 표준출력에 프레임당 한 줄. 사람이 읽는 로그는 표준에러로 분리돼 있다.

> **카메라 장착 오프셋은 Pi 몫이다.** 계약 좌표가 카메라 기준이므로 젯슨은 보정하지
> 않는다(1.0의 `CAMERA_OFFSET_X_M`/`Z_M`은 제거했다). 카메라가 로봇 중심에서 벗어나
> 달려 있으면 실측해서 Pi의 주행 계산에 반영해야 한다.

---

## 5. 젯슨 → 라즈베리파이 데이터 연결 흐름

```
                    ┌──────────────── 젯슨 (192.168.50.2) ───────────────────┐
   USB 카메라 ──────▶│  combined_main.py (한 프로세스, 같은 프레임)            │
                    │    ├─ AprilTag 인식 ──┐                                │
                    │    └─ YOLO 탐지·추적 ─┼─ 대표이미지 선별                │
                    │                       │                                │
                    │   [디스크 스풀] ◀─────┘                                │
                    └────────┬──────────────────────────┬────────────────────┘
                             │ ①                        │ ②
                    MQTT robot/edge/apriltag       HTTP multipart POST
                    (QoS 0, 매 프레임)              /v1/detection-events
                             │                          │
                    ┌────────▼──────────────────────────▼────────────────────┐
                    │        라즈베리파이 (192.168.50.1) — 다른 담당자        │
                    │   ① 주행 제어      ② 센서값 주입 후 수집서버로 릴레이   │
                    └────────────────────────────────────────────────────────┘
```

### ① AprilTag 제어 포즈 — MQTT

| 항목 | 값 |
|---|---|
| 브로커 | Pi의 mosquitto, `${PI_HOST}:1883` (Pi에서 `0.0.0.0:1883`으로 열려 있음) |
| 토픽 | `robot/edge/apriltag` (QoS 0), `robot/edge/status` (QoS 0) |
| retain | 사용 안 함 — 재접속 시 과거 관측으로 주행하면 안 되기 때문 |
| 브로커 부재 시 | 경고만 남기고 인식은 계속. paho 자동 재연결에 맡긴다 |
| Pi 쪽 소비자 | `robot-apriltag.service` → `/home/pi/robot-comms/pi/apriltag_receiver.py` |

**토픽 이름 주의 (2026-08-06 실측으로 확인)**: Pi의 `apriltag_receiver.py`는 코드 기본값이
`robot/control/apriltag`이지만, 서비스가 읽는 `apriltag.env`가 `APRILTAG_TOPIC=robot/edge/apriltag`로
덮어쓰고 있어 **실제로는 젯슨과 일치한다**. Pi 브로커를 6초간 구독해 젯슨이 실제로
`robot/edge/apriltag`에 발행 중인 것도 확인했다(`{"seq":..., "ts":..., "tags":[]}`).
env 파일이 사라지면 코드 기본값으로 돌아가 **조용히 어긋나므로** 이 줄을 지우지 말 것.

### ② 야생동물 detection-event — HTTP multipart

| 항목 | 값 |
|---|---|
| 대상 | `http://${PI_HOST}:8080/v1/detection-events` |
| 형식 | `multipart/form-data` — 수집서버 계약과 동일. Pi는 센서값을 주입해 그대로 릴레이한다 |
| Pi 쪽 수신자 | `waildscope-detection.service` → `/home/pi/waildscope/detection_ingest.py` (aiohttp) |
| 신뢰성 | **디스크 스풀**. Pi가 꺼져 있거나 링크가 끊겨도 유실되지 않는다 |
| 재시도 | 지수 백오프 2초 → 최대 60초, **횟수 제한 없음** (Pi는 언젠가 돌아온다) |
| 폐기 조건 | 400/401/403/413/415/422 (요청 자체가 잘못돼 재시도해도 같음) 또는 스풀 20000건 초과 |
| 중복 방지 | `event_id`가 결정론적 UUIDv5라 재전송해도 서버에 한 번만 저장된다 |

**2026-08-03 실측 확인**: Pi가 꺼진 상태로 `--relay`를 돌려 detection-event 6건이
스풀에 적재되고, 연결 실패 후에도 디스크에 그대로 보존되는 것을 확인했다. Pi가 켜지면
백그라운드 스레드가 이어서 전송한다.

---

## 5.1 Pi 수신측 상세 (2026-08-06 read-only 조사)

Pi 쪽 구현은 다른 담당자 영역이라 **읽기만** 했다. 젯슨이 무엇을 보내야 하는지, 보낸 것이
어디서 어떻게 처리되는지를 확정하기 위한 기록이다.

### 전체 경로

```
젯슨                          Pi (raspberrypi)                     외부
─────                        ──────────────────                   ─────
combined_main.py --relay
  └ HttpDetectionSender
      └ jetson_sender.submit()
          └ 스풀 ${SPOOL_DIR}
              └ sender_loop ──POST──▶ detection_ingest.py :8080
                 (multipart)          ├ 검증 (JPEG/event_id/captured_at/conf)
                                      ├ 멱등: 큐에 event_id 디렉터리 있으면 duplicate
                                      ├ captured_at RFC3339 정규화
                                      ├ 센서 4필드 주입 (sensors.py)
                                      └ collector.enqueue()
                                          └ /var/lib/waildscope/queue/<event_id>/
                                              └ collector.uploader_loop
                                                  └──mTLS POST──▶ collector.waildscope.site:8443
                                                                   /v1/detection-events
```

### 필드별 — 누가 채우는가

| 필드 | 젯슨 | Pi | 비고 |
|---|:--:|:--:|---|
| `image` | ✅ | — | JPEG. Pi가 SOI/EOI(`ffd8`/`ffd9`)를 검사한다. 8MB 초과 시 413 |
| `event_id` | ✅ | (fallback) | **젯슨이 만든다.** Pi는 없으면 400. Pi의 `collector.make_event_id`는 같은 공식이지만 젯슨이 항상 보내므로 실사용되지 않는다 |
| `device_id` | ✅ | (fallback) | 없으면 Pi가 `collector.DEVICE_ID`(`JIRI-CAM-01`)로 채운다 |
| `captured_at` | ✅ | 정규화 | Pi가 epoch·`Z`·오프셋 없음·공백 구분을 전부 받아주고 RFC3339(초 단위)로 맞춘다. **오프셋이 없으면 UTC로 가정**하므로 젯슨은 반드시 오프셋을 붙여 보낸다 |
| `detection_confidence` | ✅ | — | `0.0~1.0` 밖이거나 숫자가 아니면 400 |
| `first_seen_at` | ✅ | ❌ 버림 | 2026-08-06 추가. 아래 "트랙 시간 3필드" 참조 |
| `last_seen_at` | ✅ | ❌ 버림 | 〃 |
| `duration_ms` | ✅ | ❌ 버림 | 〃 |
| `temperature_c` | — | ✅ | Pi의 `sensors.read_climate()` |
| `humidity_percent` | — | ✅ | 〃 |
| `latitude` | — | ✅ | Pi의 `sensors.read_location()` (`site.json` 기반) |
| `longitude` | — | ✅ | 〃 |
| `s3_key` / `object_key` | — | — | 수집서버가 만든다. 업로드 응답의 `object_key`로 돌아온다 |
| 종 힌트 | — | — | 현 펌웨어는 이진 탐지기(animal/person/vehicle)라 종을 모른다. Core AI 영역 |

### `event_id` — 젯슨이 만든다

```
uuid5(NAMESPACE_URL, f"urn:waildscope:{device_id}:{captured_at}")
```

젯슨(`jetson_sender.make_event_id`)과 Pi(`collector.make_event_id`)가 **같은 공식**을 쓰지만,
Pi의 것은 젯슨이 값을 안 보냈을 때의 fallback이고 `detection_ingest.py`는 `event_id`가 없으면
400을 준다. 그래서 실운영에서는 항상 젯슨 값이 쓰인다.

`captured_at`을 밀리초까지 넣는 이유가 여기 있다 — 같은 트랙의 대표 이미지가 같은 초에
몰리면 `event_id`가 충돌해 뒤 이미지가 중복으로 버려진다.

**first-write-wins가 두 계층에 있다.** 젯슨 스풀(`submit()`이 같은 이름 디렉터리가 있으면
즉시 반환)과 Pi 큐(`os.path.exists(QUEUE_DIR/event_id)`면 `{"duplicate": true}`) 양쪽에서
같은 `event_id`의 두 번째 쓰기를 버린다.

> 참고: `pipeline/sender.py`의 docstring은 "event_id를 **Pi가** `device_id:track_id:first_seen_at`
> UUIDv5로 만든다"고 적고 있다. 그것은 아래 "쓰이지 않는 경로"인 MQTT 관측 계약의 규칙이고,
> **실운영 HTTP 경로와는 다르다.** 혼동하지 말 것.

### 응답 코드

| 코드 | 본문 | 젯슨의 처리 |
|---|---|---|
| 200 | `{"event_id":…, "queued":true, "injected":[…]}` | 스풀에서 삭제 |
| 200 | `{"event_id":…, "duplicate":true}` | 스풀에서 삭제 (같은 처리) |
| 400 | `{"error":…}` | **폐기** — 재시도해도 같다 |
| 413 | `{"error":"too large"}` | 폐기 |
| 507 | `{"error":"disk full"}` / `queue full (N)` | 스풀에 두고 백오프 재시도 |

신규 접수가 **201이 아니라 200**인 것은 의도된 설정이다. Pi의 `/etc/waildscope/ingest.env`에
`INGEST_CREATED_STATUS=200`이 박혀 있고, 그 이유는 젯슨 클라이언트가 성공으로 인정하는
코드가 `(200, 202)`뿐이라 201을 주면 젯슨이 스풀에서 지우지 않고 무한 재전송하기 때문이다.

### 트랙 시간 3필드 — 보내지만 Pi에서 버려진다

`first_seen_at` / `last_seen_at` / `duration_ms`를 2026-08-06에 추가했다. 조사 결과:

- **에러는 나지 않는다.** `detection_ingest.py`의 파트 읽기 루프는 `image`가 아닌 모든 파트를
  dict에 담을 뿐, 정의되지 않은 필드를 거부하지 않는다(느슨한 파싱). 필수 5개만 검증한다.
- **하지만 Pi에서 버려진다.** `collector.enqueue()`가 고정 키워드 인자만 받고 `**kwargs`가
  없어서, dict에 담긴 나머지 필드는 그대로 사라진다. `collector._build_form()`도 9개 필드만
  수집서버로 올린다.
- **이름 충돌 없다.** Pi 전체에서 `first_seen`/`last_seen`/`duration_ms`가 나오는 곳은
  `robot-comms/pi/autonomous.py`의 지역 변수 `self._last_seen`(AprilTag 주행용)뿐이고,
  전혀 다른 프로세스라 무관하다.

즉 **화면에 반영되려면 Pi와 백엔드 양쪽이 먼저 이 필드를 받아야 한다.** 젯슨은 계약상 옳은
값을 내보내는 쪽이 맞으므로 그대로 두고, 수신측 대응은 해당 담당자 영역으로 남긴다.

실측 검증 (2026-08-06, `samples/sample_1.mp4` → 가짜 수신 서버, 실제 Pi는 건드리지 않음):

```
event_id               a47b4f97-1bdd-5fc4-ba54-9f2a095c7fe2
device_id              JIRI-CAM-01
captured_at            2026-08-06T05:39:23.043          ← 오프셋 없음 (아래 주의)
detection_confidence   0.936
first_seen_at          2026-08-06T14:38:55.022+09:00
last_seen_at           2026-08-06T14:39:34.041+09:00
duration_ms            39019
```

> ⚠️ **`captured_at`만 오프셋이 없다.** `combined_main.py`가 `datetime.now()`(naive)로 만들고
> 컨테이너 TZ가 UTC라 UTC 벽시계가 그대로 나간다. Pi가 "오프셋 없음 → UTC로 가정"으로
> 받아주기 때문에 **지금은 값이 맞다**. 다만 컨테이너에 `TZ=Asia/Seoul`이 들어가는 순간
> 같은 문자열이 KST를 뜻하게 되는데 Pi는 여전히 UTC로 읽어 **9시간 어긋난다.**
> 트랙 시간 3필드는 `+09:00`을 명시하므로 이 문제가 없다 — 위 예시에서 두 표현이
> 9시간 차이나 보이는 것은 같은 시각의 다른 표기일 뿐이다.

### 쓰이지 않는 경로 — MQTT 관측 (`robot/edge/observation`)

`pipeline/sender.py`(`ObservationSender` + `ObservationPublisher`)와 `pipeline/uploader.py`
(`PiCropUploader`, `POST /crops`)는 **실운영에서 돌지 않는다.**

- `combined_main.py --relay`는 `HttpDetectionSender`만 쓴다. `ObservationSender`는 `--relay`
  없이 돌릴 때 `LocalMockUploader` + `publisher=None` 조합으로만 생성된다(로컬 검증용).
- Pi에서 `robot/edge/observation`을 구독하는 코드는 없다. `apriltag_receiver.py`에 이 토픽
  이름이 나오지만 주석일 뿐이고, `robot/edge/#` 와일드카드는 `--sniff` 디버그 모드 전용이다.
- Pi의 `:8080`은 `detection_ingest.py`가 잡고 있고 라우트는 `/v1/detection-events`,
  `/healthz`, `/stats` 셋뿐이다. **`/crops` 엔드포인트는 존재하지 않는다.**

두 모듈은 계약 문서(명세 §4·§5)의 구현체로 남겨두되, 실운영 경로를 고칠 때 여기를 고치면
아무 효과가 없다는 점에 주의할 것.

### 조사에 쓴 명령 (전부 읽기 전용)

```bash
ssh pi 'systemctl list-units --type=service --state=running'
ssh pi 'ss -tlnp'                                   # :8080 python3, :1883 mosquitto
ssh pi 'systemctl cat waildscope-detection.service'
ssh pi 'cat /home/pi/waildscope/detection_ingest.py /home/pi/waildscope/collector.py'
ssh pi 'grep -rn "first_seen\|last_seen\|duration_ms" /home/pi --include=*.py'
ssh pi 'curl -s http://127.0.0.1:8080/stats'        # 큐/실패 깊이 확인
ssh pi 'timeout 6 mosquitto_sub -h 127.0.0.1 -t "robot/#" -v'
```

> **Pi 쪽 수신 구현과 Pi→수집서버 전송은 다른 담당자 영역이다.** 이 저장소는 젯슨이
> 계약대로 내보내는 것까지만 책임진다. Pi가 다른 수신 경로를 쓰면 `INGEST_PATH`
> 환경변수로 덮어쓴다.

### 환경변수

| 변수 | 기본값 | 설명 |
|---|---|---|
| `PI_HOST` | `192.168.50.1` | Pi 주소(유선 직결). **detection-event와 AprilTag MQTT가 함께 본다** |
| `DEVICE_ID` | `DEVICE_01` | 수집서버에 등록된 젯슨 ID. 불일치하면 `DEVICE_NOT_REGISTERED`로 거부된다 |
| `SPOOL_DIR` | `/var/lib/waildscope/spool` | detection-event 스풀 경로 |
| `INGEST_PATH` | `/v1/detection-events` | Pi 수신 경로 |
| `INGEST_SECRET` | (빈 값) | 설정하면 `X-Ingest-Secret` 헤더로 보낸다 |
| `APRILTAG_REPO_PATH` | `~/apriltag-navigation` | 두 저장소를 따로 둔 개발 환경에서만 필요 |

---

## 6. 테스트 결과 자료

### 6.1 모델 비교 (완료 — 2026-07-28)

같은 영상(2112×1254, 15.6초, 467프레임)으로 c와 e를 비교한 실측이다. 전체 표·근거·한계는
[`benchmark/RESULTS.md`](benchmark/RESULTS.md), 원본 데이터는 `benchmark/results/`.

| 항목 | c (imgsz=640) | e (imgsz=1280) |
|---|---|---|
| 평균 FPS | **14.56** | 5.27 |
| 엔진 로드 시간 | 3.88s | 4.33s |
| 탐지 프레임 수 (대리지표) | 447 / 467 | 426 / 467 |
| 평균 conf | 0.786 | 0.835 |
| 피크 통합메모리 | 4057MB | 4280MB |
| 평균 / 피크 GPU 사용률 | 13.0% / 87% | 58.3% / 99% |
| 오탐 (물반사·그림자) | 0건 | 0건 |

대표 이미지 19장 전수 육안 검토 완료 — c 8/8장, e 10/11장이 실제 동물이었다.

### 6.2 AprilTag 처리 속도 (완료 — 젯슨 실측, 1080p 실제 장면, 6스레드)

| `QUAD_DECIMATE` | 탐지 소요 | 비고 |
|---|---|---|
| 1.0 | 64.7ms | |
| 2.0 | 30.7ms | 원거리 태그를 놓치면 여기로 낮춘다 |
| **3.0** | **12.3ms** | 채택. 합성 영상 인식 범위 12m로 2.0과 동일 |
| 4.0 | 9.7ms | 9m·12m 태그 인식 실패 |

### 6.2b 엔진 재빌드 비교 (2026-08-03)

배포돼 있던 엔진이 로드 때마다
`Using an engine plan file across different models of devices is not recommended`
경고를 냈다. 이 젯슨·이 컨테이너에서 다시 만들어 비교했다. 서비스를 내리고 GPU를
비운 상태에서 각 3회, 정지 이미지 100장 추론이다.

| 엔진 | 1회 | 2회 | 3회 | 평균 |
|---|---|---|---|---|
| 기존 (호스트 `trtexec` 10.3.0) | 36.59 | 36.70 | 36.10 | **36.46 fps** |
| 신규 (컨테이너 `.pt` export, TRT 10.7.0) | 35.70 | 36.47 | 35.68 | **35.95 fps** |

**속도 이득은 없었다.** 오히려 1.4% 느린데 편차 범위와 겹쳐 사실상 동일하다.
그럼에도 **신규 엔진을 채택했다** — 빌드 환경이 실제 실행 환경과 일치하기 때문이다.
성능 때문이 아니라 정합성 때문의 교체다.

기존 엔진은 `MDV6-yolov10-c.engine.bak`으로 남겨뒀다(git 제외).

**경고는 없어지지 않았다 (2026-08-05 정정).** 이 절은 원래 "경고가 지적하는 잠재적
오동작 위험이 사라진다"고 적혀 있었는데, **사실이 아니다.** 재빌드한 엔진으로도
서비스가 뜰 때마다 같은 경고가 그대로 난다:

```
journalctl -u wildscope-edge -b | grep "different models of devices"
#   [TRT] [W] Using an engine plan file across different models of devices is not
#             recommended and is likely to affect performance or even cause errors.
```

**TRT 버전 불일치는 원인이 아니다.** 그 가설이라면 재빌드로 해결됐어야 한다. 실제로
확인해 보면 빌드와 로드가 같은 버전이다 — 컨테이너는 호스트의 10.3.0을 쓰지 않고
자기 것을 쓴다:

| 확인 | 값 | 확인 방법 |
|---|---|---|
| 컨테이너 런타임 TRT | **10.7.0** | `docker exec wildscope-edge python3 -c "import tensorrt; print(tensorrt.__version__)"` |
| 실행 중 프로세스가 실제 매핑한 라이브러리 | **`libnvinfer.so.10.7.0`** | 컨테이너 안 `/proc/<pid>/maps` |
| 엔진 빌드 시 TRT | 10.7.0 (같은 컨테이너) | 위 재빌드 절차 |
| 호스트 TRT (쓰이지 않음) | 10.3.0.30 | `dpkg -l \| grep libnvinfer` |

**근본 원인은 아직 모른다.** 같은 장비·같은 TRT로 만들고 로드하는데도 경고가 나는
이유를 규명하지 못했다. 다만 **동작에는 지장이 없다** — 엔진 로드와 추론이 정상이고,
위 표(35.95 fps)와 6.4의 동시 실행 실측도 **이미 이 경고가 나는 상태에서 잰 값이다.**
경고가 성능을 갉아먹고 있다면 그 숫자에 이미 반영돼 있다는 뜻이다. 시연·운영에는
영향이 없어 지금은 알려진 무해한 잡음으로 두고, 남은 과제로
[6.5 미해결 항목](#65-미해결-항목)에 올려뒀다.

> **교훈은 재빌드 자체가 아니라 검증이다.** 이 절은 재빌드로 경고가 해소될 것이라는
> *기대*를 검증된 결과처럼 적어뒀었다. 엔진 교체 판단(환경 정합성)은 지금도 유효하지만,
> 경고 해소는 실제로 로그를 확인하고 적었어야 했다.

> 함께 나던 `Unable to automatically guess model task` 경고는 엔진 문제가 아니었다.
> 엔진을 바꿔도 그대로 났고, 로드할 때 `YOLO(path, task="detect")`로 task를 명시해서
> 해소했다. 두 경고는 원인이 서로 달랐다.

### 6.3 통합 실행 예비 측정 (2026-08-03, 녹화 영상)

`samples/sample_2.mp4`(670×1018, 209프레임)로 돌린 값이다. 처리 속도는 6.4의 카메라
실측을 볼 것 — 이 항목은 **탐지·선별·전송 경로가 끝까지 동작하는지**를 보여주는 자료다
(6.4의 실내 장면에서는 동물이 없어 track이 생성되지 않았다).

| 조건 | 결과 |
|---|---|
| AprilTag + YOLO, 전송 없음 | 209프레임 / 16.3초 = **12.8 fps** |
| AprilTag + YOLO, `--relay` (스풀 적재 포함) | 209프레임 / 23.4초 = **8.9 fps** |
| 산출물 | track 2건, 대표 이미지 6장, detection-event 6건 스풀 적재 |

이전 별도 측정에서 같은 프레임에 둘 다 돌렸을 때 43.7ms(22.9fps), 두 기능 간 경합은
4.6ms에 불과했다 — 합치는 비용이 프로세스를 번갈아 띄우는 비용(전환마다 엔진 재로드
3.88초)보다 훨씬 싸다는 것이 통합 실행기를 쓰는 근거다.

### 6.4 YOLO + AprilTag 동시 실행 성능 (카메라 실측 — 2026-08-03)

Logitech Brio 100 실연결, **1920×1080 MJPG 협상 확인**, 25W 모드, 실내 장면.
컨테이너로 `combined_main.py`를 구성별로 45~60초씩 돌린 실측치다.

| 조건 | 프레임 / 시간 | FPS | 프레임당 지연 |
|---|---|---|---|
| AprilTag 단독 (`--no-wildlife`) | 991 / 43.2초 | **23.0** | 43.5ms |
| YOLO 단독 (`--no-apriltag`) | 1255 / 43.3초 | **29.0** | 34.5ms |
| 동시 실행 | 869 / 63.1초 | **13.8** | 72.5ms |
| 동시 실행 + `--relay` | 667 / 48.4초 | **13.8** | 72.5ms |

단독 지연의 단순 합이 78.0ms인데 동시 실행 실측이 72.5ms다 — **둘을 합쳐도 경합으로
인한 추가 비용이 없다.** 통합 실행기가 두 프로세스를 번갈아 띄우는 방식보다 나은 이유가
카메라 점유 문제만이 아니라는 근거다. `--relay`를 켜도 FPS가 그대로인 것은 전송이
백그라운드 스레드에서 돌기 때문이다.

**자원 사용** (`tegrastats --interval 500`, 동시 실행 + `--relay` 구동 중 138샘플):

| 항목 | 평균 | 피크 |
|---|---|---|
| RAM | 2044MB / 7620MB | 2276MB |
| GPU 사용률 (GR3D) | 13.5% | 83% |
| 온도 (tj) | 46.8°C | 47.3°C |
| 전력 (VDD_IN) | 4.23W | 4.63W |

메모리·온도·전력 모두 여유가 크다(25W 예산에서 4.6W, 메모리 30%). 병목은 CPU 쪽
프레임 처리다.

**확인 결과**

- [x] 카메라 실해상도가 1920×1080 MJPG로 협상됨 (무압축이면 5fps로 떨어진다)
- [x] AprilTag 발행 속도가 계약 하한 10Hz 이상 — 동시 실행에서도 13.8Hz로 여유 있음
- [x] 실제 프레임 캡처 확인 (90프레임 전수 검사, 단색·무신호 프레임 0건)
- [x] **전원 사이클 후 자동 기동** — 실제 재부팅으로 확인, 24초 만에 두 파이프라인 정상 기동 (7절)
- [x] **재부팅을 넘는 스풀 보존** — 남아 있던 detection-event 2건이 부팅 직후 자동 재시도 (7절)
- [ ] 장시간(30분+) 연속 실행 시 메모리 증가·온도 스로틀링 여부
- [ ] Pi 연결 상태에서 detection-event가 실제로 전송되고 스풀이 비워지는지
- [ ] **실제 동물 대상 탐지 검증** — 이번 측정은 실내 장면이라 track이 한 건도 생성되지
      않았다. 처리 속도는 유효하지만 탐지·전송 경로의 카메라 실측은 아직 없다
      (녹화 영상 기준 검증은 6.3 참조)

재측정 명령:

```bash
python3 combined_main.py --relay          # 종료(Ctrl+C) 시 "N프레임 / N초 = N fps"
tegrastats --interval 500 > /tmp/combined_tegrastats.log   # 별도 터미널에서 병행
```

### 6.5 미해결 항목

1. `quality_score` 정규화 여부 — 0~1로 정규화할지 원시 합산값(2.6~3.1 범위)을 그대로 넘길지 Core AI팀 확인 필요
2. 정답 라벨 기반 정식 재현율 측정 — 현재 "탐지 프레임 수"는 대리지표일 뿐
3. 원거리 소형 객체·다수 개체·저조도·가림 조건에서 c vs e 재검증
4. 카메라 장착 오프셋 실측 — 계약 좌표가 카메라 기준이므로 **Pi**가 흡수해야 한다
5. `SHARPNESS_THRES=220`은 영상 1편으로 보정한 값 — 추가 데이터로 재검증 필요
6. `Using an engine plan file across different models of devices` 경고의 원인 — 같은
   장비·같은 TRT 10.7.0으로 빌드·로드하는데도 계속 난다([6.2b](#62b-엔진-재빌드-비교-2026-08-03)).
   동작에는 지장이 없으나 원인 미규명

---

## 7. 부팅 자동 시작 (systemd)

전원을 켜면 `wildscope-edge.service`가 컨테이너를 띄우고 `combined_main.py --relay`를
실행한다. **유닛은 하나뿐이다** — 카메라를 한 프로세스만 열 수 있기 때문이다.

```bash
# 1) 이미지 빌드 (최초 1회, 약 2분)
docker build -t wildscope:latest .

# 2) 유닛 설치 + 부팅 등록 + 즉시 시작
sudo scripts/install-systemd.sh

# 3) 확인
systemctl status wildscope-edge
journalctl -u wildscope-edge -f
```

설치 스크립트가 유닛 안의 경로를 **실행 위치로 치환해서** 설치하므로, 이 폴더를
어디에 두든(`~/wildscope-edge`, `~/S15P11D103/edge_ai` 등) 그대로 동작한다.
현재 젯슨의 운영 경로는 `~/wildscope-edge`다.

### 7.1 카메라를 꽂으면 바로 뜬다 (udev)

`systemd/99-wildscope-camera.rules`가 `/etc/udev/rules.d/`에 함께 설치된다.
**유닛만 설치하고 이 규칙을 빼면 안 된다** — 유닛이 `/dev/wildscope-cam`을 `--device`로
쓰기 때문에 심링크가 없으면 카메라를 못 찾고 재시도만 반복한다.
`scripts/install-systemd.sh`가 둘을 같이 설치하므로 그 스크립트로 설치할 것.

규칙이 하는 일은 둘이다.

| 하는 일 | 왜 필요한가 |
|---|---|
| `SYMLINK+="wildscope-cam"` | 재연결 시 커널이 `video0` 대신 `video2`를 줄 수 있다. 유닛은 심링크만 보므로 번호가 바뀌어도 상관없다 |
| `ENV{SYSTEMD_WANTS}+="wildscope-edge.service"` | 꽂는 즉시 서비스를 띄운다. 없어도 `Restart=always`가 10초 뒤 살려내지만 그 대기를 없앤다 |

`ATTR{index}=="0"`으로 캡처 노드만 고른다. Brio 100은 노드를 둘 만드는데
(`video0`=영상, `video1`=메타데이터) 같은 USB 장치라 VID/PID로는 안 갈리고 `index`로만
갈린다. 이 줄이 없으면 메타데이터 노드에 심링크가 붙어 카메라가 안 열린다.

모델을 특정하지 않고 **UVC 웹캠 일반**으로 매칭한다 — 카메라를 다른 모델로 바꿔도 그대로
동작해야 하기 때문이다. USB 카메라를 두 대 이상 꽂을 일이 생기면 규칙에
`ATTRS{idVendor}`/`ATTRS{idProduct}`를 추가해 한 대만 고른다.

```bash
ls -l /dev/wildscope-cam          # -> /dev/video0
udevadm test /sys/class/video4linux/video0 2>&1 | grep -E "SYMLINK|SYSTEMD_WANTS"
```

> **udev는 편의 장치이고 안전망은 여전히 `Restart=always`다.** 규칙이 안 먹는 상황
> (다른 카메라, 규칙 미설치)에서도 유닛은 재시도 루프로 버틴다. 그래서 유닛은
> `BindsTo=`가 아니라 `After=dev-wildscope\x2dcam.device`로 **순서만** 잡는다 —
> `BindsTo`로 묶으면 카메라가 없을 때 유닛이 아예 정지해 재시도 루프가 사라진다.

### 실제 재부팅 검증 (2026-08-03)

`systemctl restart`가 아니라 **전원 사이클을 실제로 돌려서** 확인한 결과다.

| 확인 항목 | 결과 |
|---|---|
| 부팅 → 서비스 기동 | 부팅 10:15:06 → 서비스 active 10:15:30 (**24초**), 사람 개입 없음 |
| 카메라 협상 | `fourcc=MJPG` — 부팅 직후에도 MJPG로 정상 협상 |
| 모델 로드 | `MDV6-yolov10-c.engine` 로드 성공 |
| 두 파이프라인 기동 | `통합 실행 시작 (AprilTag=True, 야생동물=True, relay=True)` |
| **스풀 내구성** | 재부팅 전 스풀에 남아 있던 detection-event 2건을 **부팅 직후 자동 재시도** |

스풀 내구성이 이번에 처음 실제 전원 사이클로 확인됐다. 로그의
`이전 부팅에서 남은 예약 — 즉시 재시도: <event_id>`가 그 근거다. Pi가 꺼진 채로
젯슨만 재부팅해도 관측이 유실되지 않는다.

> `ExecStartPre`의 `Error response from daemon: No such container` 는 정상이다.
> 이전 컨테이너를 지우는 선처리인데 부팅 직후에는 지울 게 없어서 나는 메시지이고,
> `-` 접두사로 실패를 무시하도록 해뒀다(`status=0/SUCCESS`).

동작 특성:

| 상황 | 동작 |
|---|---|
| 카메라 미연결 | 컨테이너가 즉시 실패 → 10초 뒤 재시도를 **영구히** 반복 |
| 카메라 재연결 | udev가 심링크를 다시 만들고 서비스를 **즉시** 띄운다. udev가 없어도 재시도 루프가 10초 안에 받아낸다 |
| Pi 미연결 | 정상 동작. detection-event는 스풀에 쌓이고 Pi 복귀 시 자동 전송 |
| 프로세스 종료·크래시 | `Restart=always`로 10초 뒤 재시작 |
| 재부팅 | 스풀이 디스크에 남아 있어 이어서 전송된다 (**실측 확인**, 위 표 참조) |

설정을 바꾸려면 `/etc/systemd/system/wildscope-edge.service`의 `Environment=` 줄
(`PI_HOST`, `DEVICE_ID`, `SPOOL_DIR`)을 고치고 `sudo systemctl daemon-reload &&
sudo systemctl restart wildscope-edge`.

> 스풀 전송은 추론 프로세스 안의 백그라운드 스레드가 담당한다. `sender_daemon.py`는
> 이를 **별도 프로세스로** 돌리고 싶을 때 쓰는 대안이며, 두 방식을 **동시에 돌리면 안
> 된다** — 같은 스풀 디렉터리를 두 프로세스가 집어가 중복 전송이 발생한다.

### 유닛은 몇 개인가 — "카메라/야생동물/AprilTag 3개"가 아니다

세 기능이 각각 유닛일 것으로 오해하기 쉬우므로 명시한다. **운영 유닛은
`wildscope-edge.service` 하나뿐이고**, 카메라·야생동물 탐지·AprilTag 인식은 그 한
프로세스(`combined_main.py`) 안의 세 단계다. 카메라를 한 프로세스만 열 수 있어서
쪼갤 수 없다. 상태 확인은 유닛 하나만 보면 된다:

```bash
systemctl status wildscope-edge
# 세 기능이 다 떴는지는 이 한 줄로 확인한다
journalctl -u wildscope-edge -b | grep "통합 실행 시작"
#   -> 통합 실행 시작 (AprilTag=True, 야생동물=True, relay=True)
```

### `waildscope-sender.service` — 중복 전송 위험 (정리 필요)

젯슨에는 위 유닛 말고 `waildscope-sender.service`가 하나 더 enabled·active로 남아 있다.
이것이 `sender_daemon.py`를 **별도 프로세스로** 돌리는 쪽인데, 위 경고에 해당하는
바로 그 조합이다. 게다가 실행 경로가 이 저장소가 아니라 **옛 폴더
`/home/ssafy/aiot/`** 이다 (2026-08-03 구조 교체 이전 사본).

지금 당장 중복 전송이 나지는 않는다 — 스풀 경로가 서로 달라(`/etc/waildscope/sender.env`
쪽이 `/home/ssafy/aiot` 기준) 19시간 동안 0건을 집어갔다. 하지만 `SPOOL_DIR`을 맞추는
순간 같은 이벤트를 두 프로세스가 전송한다. `event_id`가 결정론적 UUIDv5라 수집서버에
중복 저장되지는 않지만, 불필요한 전송과 혼란스러운 로그가 남는다.

**정리 (루트 권한 필요):**

```bash
sudo systemctl disable --now waildscope-sender.service
```

---

## 8. 실행 환경

YOLO는 `ultralytics`/`torch`가 필요한데 호스트에 설치돼 있지 않다. **모든 실행은
`wildscope:latest` 컨테이너 안에서 한다.**

```bash
docker build -t wildscope:latest .

docker run --rm --runtime nvidia --network host \
  --user "$(id -u):$(id -g)" --group-add 44 \
  --device /dev/video0 \
  -e YOLO_CONFIG_DIR=/tmp -e HOME=/tmp \
  -e PI_HOST=192.168.50.1 -e DEVICE_ID=JIRI-CAM-01 \
  -v "$PWD":/workspace -w /workspace \
  wildscope:latest python3 combined_main.py --relay
```

각 옵션이 왜 필요한지:

| 옵션 | 이유 |
|---|---|
| `--runtime nvidia` | TensorRT가 이미지에 없다. 호스트 것을 마운트해준다. **빼면 엔진 로드가 실패한다** |
| `--network host` | Pi의 8080(HTTP)·1883(MQTT)에 붙어야 한다 |
| `--user` | 빼면 컨테이너가 root로 돌아 crop·스풀 산출물이 root 소유로 생기고 호스트에서 지우려면 sudo가 필요해진다 |
| `--group-add 44` | `video` 그룹. `--user`로 돌리면서 `/dev/video0`를 읽으려면 필요하다 |
| `YOLO_CONFIG_DIR`·`HOME=/tmp` | `--user`로 돌리면 ultralytics가 기본 설정 경로에 쓸 수 없다 |
| `--device /dev/video0` | USB 카메라 |

---

## 9. 저장소 구조

```
wildscope-edge/
├── combined_main.py            통합 실행기 (운영 진입점, YOLO + AprilTag)
├── apriltag_main.py            AprilTag 단독 실행
├── calibrate.py                카메라 캘리브레이션
├── jetson_sender.py            detection-event 스풀 + 전송 클라이언트
├── sender_daemon.py            전송만 별도 프로세스로 돌릴 때의 대안
├── pipeline/                   YOLO 야생동물 탐지 (Phase 1~6)
├── apriltag_nav/               AprilTag 인식
├── systemd/                    부팅 자동 시작 유닛 + 카메라 udev 규칙
├── scripts/                    설치·유지보수 스크립트
├── tools/                      디버그 도구 (MJPEG 스트리밍, 단발 촬영 전송)
├── benchmark/                  성능 측정 코드 + 결과 원본
├── samples/                    샘플 데이터셋 정의 (영상은 git 제외)
├── docs/                       명세서 · AprilTag 가이드
├── Dockerfile / requirements.txt
└── MDV6-yolov10-c.engine       (git 제외 — 위 "모델 준비" 참조)
```

각 파이프라인 모듈은 단독 실행으로 자체 검증이 가능하다:
`python3 -m pipeline.quality`, `python3 -m pipeline.cropper` 등.

### 미리보기 스트리밍 (운영 중 상시 사용)

**서비스가 도는 동안 브라우저로 바로 열면 된다** — 별도로 띄울 게 없다.

```
http://192.168.100.223:8090/          탐지 결과가 그려진 화면
http://192.168.100.223:8090/stream    MJPEG 원본 (multipart/x-mixed-replace)
http://192.168.100.223:8090/healthz   관전자 수·발행 프레임 수 JSON
```

AprilTag는 초록 테두리·ID·거리(`Z:`)·좌우 오프셋(`X:`)·bearing·3D축(`apriltag_nav.viz.draw`),
야생동물은 `animal #<track_id> <conf>` **형광 분홍**(`#FF10F0`) 박스로 그린다. 원래 빨강이었는데
시연 화면에서 배경과 잘 갈라지지 않아 바꿨다. 색·두께는 `config.STREAM_BOX_COLOR`(**BGR 순서**,
RGB로 적으면 색이 뒤바뀐다)·`STREAM_BOX_THICKNESS`(4)·`STREAM_LABEL_THICKNESS`(2)에서 조정한다.

페이지 헤더는 **하드코딩이 아니라 설정값에서 만든다**(`stream_server._build_page()`). 범례
색은 `STREAM_BOX_COLOR`를, 전송 지연 문구는 `MAX_LOST_FRAMES ÷ TRACK_END_FPS_REFERENCE`를
직접 읽는다 — 박스 색을 빨강에서 분홍으로 바꿨을 때 이 페이지만 "빨간 박스"로 남아 있던
적이 있어서 그렇게 바꿨다. 설정을 고치면 문구도 같이 따라온다.

우측의 **현재시각은 보는 사람의 기기 시계**를 KST로 찍은 것이다(`Intl.DateTimeFormat`,
`timeZone: 'Asia/Seoul'`). 젯슨 컨테이너는 UTC로 돌아서 서버 시각을 그대로 내보내면
대시보드의 `+09:00` 값과 9시간 어긋나 보이기 때문이다.

> `viz.draw`의 세로 기준선(회색)은 미리보기에서는 끈다(`center_line=False`). 정렬 확인용
> 이라 디버그 도구(`apriltag_main.py`, `scripts/apriltag_live.py`)에서는 그대로 켜져 있지만,
> 스트리밍 화면에서는 한가운데를 가로지르는 회색 줄로만 보인다.

**왜 별도 systemd 유닛이 아닌가.** 카메라를 여는 두 번째 프로세스가 생기면 운영
파이프라인이 카메라를 못 열고 죽는다(§1의 단일 카메라 제약). 그래서 이미 카메라를 쥔
`combined_main.py` 안에서 `pipeline/stream_server.py`가 자기 프레임을 그대로 내보낸다.
`tools/live_detect_stream.py`는 카메라를 직접 여는 옛 도구이므로 **서비스가 도는 중에는
쓰지 말 것** — 둘 중 하나가 카메라를 못 잡는다.

**추론 FPS에 영향이 없다.** 보는 사람이 없으면 주석 그리기도 JPEG 인코딩도 하지 않는다
(`has_clients()`). 관전자가 붙으면 `STREAM_MAX_FPS=10`으로 인코딩 빈도를 제한하고
`STREAM_WIDTH=960`으로 축소해 1080p 원본을 매 프레임 굽는 비용을 피한다.
실측: 관전 중 스트림 8fps 수신 확인.

| 환경변수 | 기본값 | 설명 |
|---|---|---|
| `STREAM_ENABLED` | `1` | `0`이면 스트리밍을 아예 열지 않는다 |
| `STREAM_PORT` | `8090` | Pi의 8080(detection-event 수신)과 겹치지 않게 |
| `STREAM_WIDTH` | `960` | 인코딩 전 축소 폭 |
| `STREAM_QUALITY` | `70` | JPEG 품질 |
| `STREAM_MAX_FPS` | `10` | 인코딩 빈도 상한 |

포트가 이미 물려 있으면 경고만 남기고 추론은 계속한다 — 미리보기는 부가 기능이다.

### 디버그 도구

```bash
# 한 장 찍어 Pi로 전송 (전송 경로만 확인)
python3 tools/capture.py --preview
# 카메라를 직접 여는 옛 스트리밍 도구 — 서비스를 내린 뒤에만 쓸 것
python3 tools/live_detect_stream.py     # http://192.168.100.223:8080/stream
```

### 원본 저장소 · 이력

이 폴더는 아래 두 저장소를 젯슨에서 합친 것이다. 원본에서 변경사항이 생기면 다시
반영해야 한다.

| 부분 | 원본 |
|---|---|
| `pipeline/`, `combined_main.py`, `jetson_sender.py`, `benchmark/` | `Freather/jetson-wildlife-detection` |
| `apriltag_nav/`, `apriltag_main.py`, `calibrate.py` | `Freather/apriltag-navigation` |

> **2026-08-03 구조 교체.** 이전 `edge_ai/`는 `wildscope/` 패키지 구조였고 개인 저장소
> `Freather/wildscope-inference`에서 subtree로 올라와 있었다. 그 버전은 전송이 구 설계
> (MQTT 관측 + `/crops` 업로드)에 머물러 있고 정차 게이팅도 남아 있어서, 젯슨에서 실제로
> 검증한 현행 통합본으로 통째로 교체했다. **subtree 연결은 끊겼다** —
> [`docs/PUSH-절차.md`](docs/PUSH-절차.md) 상단 경고 참조.
