"""WildScope 온디바이스 파이프라인 설정값.

야생동물 객체 인식·이미지 전처리 명세서 기준 상수. 전부 여기서 조정한다.
"""

import os

# ── 디바이스 ─────────────────────────────────────────────
# collector 에 등록된 촬영 주체(젯슨) ID. detection-event 의 device_id 로 나가며, 등록된
# 값과 다르면 collector 가 DEVICE_NOT_REGISTERED 로 거부한다. jetson_sender 와 같은
# DEVICE_ID 환경변수를 쓰므로 `export DEVICE_ID=JIRI-CAM-01` 한 번으로 양쪽이 일치한다.
DEVICE_ID = os.environ.get("DEVICE_ID", "DEVICE_01")

# ── 카메라 (Phase 1) ─────────────────────────────────────
CAMERA_INDEX = 0
CAMERA_WIDTH = 1280
CAMERA_HEIGHT = 720
CAMERA_FPS = 30
CAMERA_RETRY_INTERVAL_S = 1.0          # cap.isOpened() 실패 시 재시도 간격
CAMERA_MAX_CONSECUTIVE_FAILURES = 10   # 이 횟수만큼 연속으로 read() 실패하면 재연결 시도

# ── 탐지 (Phase 2) ───────────────────────────────────────
DETECTOR_ENGINE_PATH = "MDV6-yolov10-c.engine"  # c/e 둘 다 돌릴 수 있게 모델 비종속 파라미터
DETECTOR_IMGSZ = 640
CONF_THRES = 0.25              # 재현율 우선으로 낮춰서 시작. 오탐 과다 시 0.40까지 조정
NMS_IOU = 0.50
MIN_OBJECT_AREA_RATIO = 0.01   # 전체 프레임 면적의 1% 미만 객체는 제외
ANIMAL_CLASS_IDX = 0           # MDV6 모델 실측 확인: {0: 'animal', 1: 'person', 2: 'vehicle'}

# 시각화 (얇은 박스/라벨)
VIZ_BOX_THICKNESS = 1
VIZ_TEXT_SCALE = 0.4
VIZ_TEXT_THICKNESS = 1
VIZ_LABEL_FORMAT = "animal {conf:.2f}"

# ── 추적 (Phase 3, ByteTrack 확정값) ─────────────────────
# ultralytics 기본 bytetrack.yaml을 그대로 쓰지 않는다 — track_buffer가 30으로 고정이라
# 아래 MAX_LOST_FRAMES와 어긋난다. 설정 파일은 tracker.tracker_config_path()가 이 값들에서
# 생성한다(사유는 그 함수 주석 참조).
TRACK_CONF = 0.40

# 새 track을 시작할 최소 신뢰도. 이 값보다 낮은 탐지는 기존 track을 이어가는 데는 쓰이지만
# 새 id를 만들지는 못한다. ultralytics 기본값 0.25를 그대로 쓴다.
#
# **0.55로 올리려다 실측으로 기각했다 (2026-08-06).** 동기는 1프레임짜리 쓰레기 track이
# 계속 생기는 것이었다(avg_conf 0.407 / 0.432 / 0.492). "MIN_TRACK_AVG_CONF(0.65)가 어차피
# 평균 0.65를 요구하니 0.55 문턱은 공짜"라고 봤는데 **틀렸다** — track은 낮은 신뢰도로
# 시작해서 평균이 높아질 수 있다. sample_1.mp4 A/B에서 `track 16`(13프레임, avg 0.768,
# 유효 판정)이 통째로 사라졌다. 첫 탐지가 0.55에 못 미쳐 track 자체가 시작되지 않았다.
#
# 애초에 쓰레기 track은 MIN_VALID_FRAMES(3)에 걸려 전송되지 않는다 — 로그가 지저분해질
# 뿐이다. 로그 소음과 실제 관측을 맞바꿀 이유가 없다.
NEW_TRACK_THRESH = float(os.environ.get("NEW_TRACK_THRESH", "0.25"))
# 이 이상 연속 미탐지면 track 종료. **프레임 수지 시간이 아니다** — 아래 환산의 전제가
# 깨지면 실제 대기 시간도 같이 변한다.
#
# 55 = 5.0초 × 11.1fps. 30프레임(≈2.2초)이던 것을 5초로 늘렸다 — 동물이 잠깐 가려지거나
# 탐지가 끊겨도 같은 관측으로 이어붙이기 위함이다.
#
# 기준 FPS 11.1은 **미리보기를 보고 있는 상태**의 실측이다(2026-08-06 시연 준비 중,
# track 로그에서 역산: track 59가 3305프레임/298.78초 = 11.06, track 51 = 11.36,
# track 47 = 11.15). 시연은 항상 화면을 켜놓고 하므로 이 조건을 기준으로 삼는다.
# README 6.4의 13.8fps는 **관전자가 없을 때** 잰 값이라 여기 쓰면 안 된다 — 관전자가
# 붙으면 주석 그리기 + JPEG 인코딩이 얹혀 11fps로 떨어진다.
#
# **구성이 바뀌면 초 환산이 달라진다**: 관전자가 없으면 13.8fps라 55프레임이 4.0초로
# 줄고, YOLO 단독(--no-apriltag)은 29fps라 1.9초밖에 안 된다. 5초를 지켜야 하는
# 상황이면 그 구성의 FPS를 재서 이 값을 다시 환산할 것.
MAX_LOST_FRAMES = 55

# 위 환산에 쓴 기준 FPS. 주석에만 적어두면 MAX_LOST_FRAMES를 고칠 때 "몇 초짜리인지"가
# 조용히 틀어지므로 값으로 뽑아둔다 — 미리보기 화면이 이걸로 초를 계산해 표시한다.
TRACK_END_FPS_REFERENCE = 11.1
MIN_VALID_FRAMES = 3        # 최소 유효 추적 프레임
MIN_TRACK_DURATION_S = 0.2

# track 전체의 평균 신뢰도 하한. **프레임 단위가 아니라 track 단위 게이트다.**
#
# 왜 필요한가 (2026-08-05 젯슨 실측): 실내 바닥에 놓인 무늬 있는 가방을 animal로
# 오탐하는 track이 잡혔다 — 9프레임·1.35초·avg 0.499·max 0.634로, 기존
# MIN_VALID_FRAMES(3)·MIN_TRACK_DURATION_S(0.2s) 필터를 모두 통과해 전송까지 갔다.
# 지속시간·프레임수로는 막을 수 없다(오탐이 오히려 더 길다). CONF_THRES/TRACK_CONF를
# 올리는 방식도 답이 아니다 — 프레임 단위 임계값을 올리면 ByteTrack의 연결까지 끊겨
# 긴 track이 토막나고, 실제 동물도 프레임별로는 0.4~0.6 구간을 자주 지난다.
#
# 반면 **track 평균**으로 보면 분리가 된다 (전송된 실제 동물 track 실측):
#   sample_1 id=1  avg 0.799 / sample_2 id=20 avg 0.940
#   sample_3 id=24 avg 0.856 / id=23 avg 0.920 / id=26 avg 0.847
#   오탐(가방)        avg 0.499
# 0.65는 이 두 군집 사이다.
#
# **알려진 대가**: sample_3 id=27(4프레임·0.37초·avg 0.493)은 실제 동물인데 이 게이트에
# 걸린다. 스치듯 지나간 관측이고 같은 영상의 다른 track 3건이 남아 장면 자체는 계속
# 보고되지만, track 단위 재현율은 6건 중 5건(83%)으로 내려간다. 원거리·저조도에서
# 놓치는 관측이 늘면 이 값을 낮춰야 한다 — 오탐과 재현율을 맞바꾸는 손잡이다.
MIN_TRACK_AVG_CONF = float(os.environ.get("MIN_TRACK_AVG_CONF", "0.65"))

# ── Crop / 전처리 (Phase 4) ──────────────────────────────
BBOX_MARGIN = 0.10          # bbox 가로·세로 각 10% 여백
MIN_CROP = 128               # 최소 crop 128x128
TARGET_SIZE = 224            # 리사이즈 목표 (종횡비 유지 + 패딩)
JPEG_QUALITY = 90            # 85~95 범위
# 파일명 규칙: DEVICE01_TRACK0007_20260720T143210_01.jpg
FILENAME_FORMAT = "{device_id}_TRACK{track_id:04d}_{timestamp}_{seq:02d}.jpg"

# ── 대표 이미지 선별 (Phase 5) ────────────────────────────
MIN_REP_IMAGES = 1
# 관측 쪼개짐 회피용 임시값, 원래 5, 근본 수정 후 되돌린다.
# (대표 이미지 1장 = detection-event 1건이라, 한 track에서 여러 장을 뽑으면 화면에서
#  같은 관측이 여러 건으로 갈라져 보인다. MAX_IMAGES_PER_TRACK와는 다른 값이다 —
#  이건 "뽑는 장수", 저건 "관측 1건에 담는 장수 상한"이다.)
MAX_REP_IMAGES = 1
MIN_TIME_GAP_S = 0.5         # 대표 이미지 간 최소 시간 간격
SHARPNESS_THRES = 220        # 야외 실측 데이터로 1차 재보정 (2026-07-28, sample_1.mp4 c 모델 결과 기준).
# 모션블러 있는 프레임(물보라 등)의 Laplacian Variance가 191~197에 몰려있고, 선명한 프레임은
# 240 이상이었음 — 원래 잠정값 50은 이 블러 구간을 전혀 걸러내지 못했음. 표본이 영상 1개뿐이라
# 추가 데이터로 재검증 필요.

# 품질 점수 가중치 (탐지신뢰도 + 객체크기 + 선명도 + 완전성 − 경계접촉 − 가림)
QUALITY_WEIGHT_CONFIDENCE = 1.0
QUALITY_WEIGHT_SIZE = 1.0
QUALITY_WEIGHT_SHARPNESS = 1.0
QUALITY_WEIGHT_COMPLETENESS = 1.0
QUALITY_PENALTY_BOUNDARY = 1.0
QUALITY_PENALTY_OCCLUSION = 1.0

PHASH_SIMILARITY_THRES = 5   # perceptual hash 해밍거리 임계값 (이하면 유사/중복으로 판단)

# 품질 점수 세부 항목 정규화용 (명세서가 "실제 데이터 검증 결과에 따라 조정"이라 명시한 잠정값)
SHARPNESS_SCORE_NORM = 200.0        # Laplacian Variance를 [0,1] 점수로 누르는 나눗값
COMPLETENESS_ASPECT_RANGE = (0.3, 3.0)  # bbox 가로/세로 비가 이 범위 밖이면 "일부만 보임"으로 감점
BOUNDARY_TOLERANCE_PX = 2           # 이 픽셀 이내로 프레임 경계에 닿으면 "접촉"으로 판정
# TODO: 명세서 8.1은 평가항목에 "밝기"를 포함하지만 8.5 품질 점수 공식에는 밝기 항목이 없음
# (명세서 자체의 불일치). 8.5 공식을 문자 그대로 따르고 밝기는 점수에 반영하지 않았음 —
# 실제 데이터로 검증할 때 밝기 포함 여부를 팀에서 확정 필요.

# ── 출력: 라즈베리파이 릴레이 (젯슨-라즈베리 내부 통신 명세서) ──
# Jetson은 인식 결과의 생산까지만 담당하고, 외부 전송(S3 업로드, Core API)은 Pi가 한다.
# S3에 직접 올리지 않는다 — 그 결정은 명세 §1의 역할 경계로 확정됐다.
#
# 유선 LAN 직결, 고정 IP. Jetson 192.168.50.2 / Pi 192.168.50.1 (명세 §2의 192.168.10.x는
# 실제 구성과 달라 폐기했다).
# 환경변수로 덮어쓸 수 있게 둔 이유: 연동 테스트에서 가짜 Pi를 127.0.0.1에 띄우거나
# 직결 링크가 내려가 WiFi로 붙어야 할 때 코드를 고치지 않아도 되게 하기 위함이다.
PI_HOST = os.environ.get("PI_HOST", "192.168.50.1")

# crop 이미지: multipart/form-data POST (§4)
CROP_UPLOAD_URL = f"http://{PI_HOST}:8080/crops"
UPLOAD_TIMEOUT_S = 5.0
# 507(disk full)만 백오프 재시도한다. 400은 payload 버그라 재시도해도 같다 (§4.2).
CROP_RETRY_BASE_S = 1.0
CROP_RETRY_MAX_S = 30.0
CROP_MAX_RETRIES_PER_TRACK = 5

# 관측 데이터: MQTT (§5). QoS 1 — Core API까지 유실 없이 가야 하므로 최소 1회 전달 보장.
MQTT_HOST = PI_HOST
MQTT_PORT = 1883
MQTT_TOPIC_OBSERVATION = "robot/edge/observation"
MQTT_QOS_OBSERVATION = 1
MQTT_KEEPALIVE_S = 15
# retain은 쓰지 않는다 — 재접속 시 과거 관측을 다시 소비하면 중복 이벤트가 된다 (§2).

MAX_IMAGES_PER_TRACK = 5  # 관측 1건에 담는 이미지 수 상한 (§5.2)
SPOOL_DIR = "spool"       # 발행하지 못한 관측을 보존하는 로컬 디렉터리
TIMEZONE_OFFSET = "+09:00"

# ── 미리보기 스트리밍 (pipeline/stream_server.py) ──────────
# 카메라를 쥔 추론 프로세스가 직접 MJPEG로 내보낸다. 카메라를 따로 여는 별도 유닛을
# 띄우면 운영 파이프라인이 카메라를 못 열고 죽으므로 그 방식은 쓰지 않는다.
# 관전자가 없으면 인코딩도 주석 그리기도 하지 않아 추론 FPS에 영향이 없다.
STREAM_ENABLED = os.environ.get("STREAM_ENABLED", "1") not in ("0", "false", "False", "")
STREAM_PORT = int(os.environ.get("STREAM_PORT", "8090"))  # Pi의 8080과 겹치지 않게
STREAM_WIDTH = int(os.environ.get("STREAM_WIDTH", "960"))  # 1080p 원본을 그대로 굽지 않는다
STREAM_QUALITY = int(os.environ.get("STREAM_QUALITY", "70"))
STREAM_MAX_FPS = float(os.environ.get("STREAM_MAX_FPS", "10"))

# 야생동물 박스 주석. **OpenCV는 BGR 순서다** — RGB로 적으면 색이 뒤바뀐다.
# (240, 16, 255) BGR = #FF10F0 형광 분홍. 원래 빨강(0,0,255)이었는데 시연 화면에서
# 배경과 잘 안 갈라져서 바꿨다. AprilTag 주석은 apriltag_nav.viz가 따로 그린다.
STREAM_BOX_COLOR = (240, 16, 255)
STREAM_BOX_THICKNESS = 4     # 원래 3
STREAM_LABEL_THICKNESS = 2
