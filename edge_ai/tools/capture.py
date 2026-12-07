"""
USB 카메라 촬영 → 파이 전송 (젯슨에서 실행)

실행
    python3 capture.py            한 장 찍어 전송
    python3 capture.py --preview  전송하지 않고 화질만 확인
    python3 capture.py --loop 10  10초마다 계속 (동작 테스트용)

실제 감지 파이프라인에서는 이 파일 대신 on_detection() 부분만
추론 코드에 옮겨 넣는다.
"""

import argparse
import sys
import time

import cv2

import jetson_sender as sender

# ---------------------------------------------------------------------------
# 설정
# ---------------------------------------------------------------------------
CAMERA_INDEX = 0          # /dev/video0. 여러 대면 1, 2...

# 이 카메라가 실제 지원하는 값으로 맞춘다.
#   확인:  v4l2-ctl -d /dev/video0 --list-formats-ext
# 지원하지 않는 값을 넣으면 카메라가 임의로 가까운 값을 고르거나 실패한다.
WIDTH, HEIGHT = 640, 480

# MJPG 를 지원하면 USB 대역폭이 절약된다. 지원하지 않으면 YUYV 로 둔다.
# 저가 웹캠은 MJPG 가 없는 경우가 많고, 그때는 이 설정이 무시되거나
# 해상도가 엉뚱하게 바뀌므로 설정 후 실제 값을 확인해야 한다.
PREFER_MJPG = True

JPEG_QUALITY = 85         # 85면 육안 차이 없이 용량이 절반. 용량이 크면 75로

WARMUP_FRAMES = 15        # 자동 노출·화이트밸런스 안정화. 첫 프레임은 보통 검다
DARK_THRESHOLD = 12       # 평균 밝기가 이보다 낮으면 경고 (렌즈 캡, 조명 부족)


def _fourcc_name(value: float) -> str:
    v = int(value)
    if v <= 0:
        return "?"
    return "".join(chr((v >> (8 * i)) & 0xFF) for i in range(4))


def open_camera(index: int = CAMERA_INDEX, verbose: bool = True):
    cap = cv2.VideoCapture(index)
    if not cap.isOpened():
        return None

    if PREFER_MJPG:
        # 설정이 받아들여졌는지는 set() 반환값으로 알 수 없다.
        # 적용 후 실제 값을 다시 읽어 확인한다.
        cap.set(cv2.CAP_PROP_FOURCC, cv2.VideoWriter_fourcc(*"MJPG"))

    cap.set(cv2.CAP_PROP_FRAME_WIDTH, WIDTH)
    cap.set(cv2.CAP_PROP_FRAME_HEIGHT, HEIGHT)

    if verbose:
        actual = _fourcc_name(cap.get(cv2.CAP_PROP_FOURCC))
        w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
        h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
        fps = cap.get(cv2.CAP_PROP_FPS)
        print(f"카메라 /dev/video{index}: {w}x{h} {actual} {fps:.0f}fps")
        if PREFER_MJPG and actual != "MJPG":
            print(f"  MJPG 미지원 — {actual} 로 동작합니다 (문제 없음)")
        if (w, h) != (WIDTH, HEIGHT):
            print(f"  요청한 {WIDTH}x{HEIGHT} 대신 {w}x{h} 로 열렸습니다")
            print("  v4l2-ctl --list-formats-ext 로 지원 해상도를 확인하세요")

    return cap


def grab(cap):
    """워밍업 후 한 프레임을 가져온다."""
    for _ in range(WARMUP_FRAMES):
        cap.read()
        time.sleep(0.03)

    ok, frame = cap.read()
    if not ok or frame is None:
        return None
    return frame


def encode(frame) -> bytes:
    ok, buf = cv2.imencode(".jpg", frame,
                           [int(cv2.IMWRITE_JPEG_QUALITY), JPEG_QUALITY])
    if not ok:
        raise RuntimeError("JPEG 인코딩 실패")
    return buf.tobytes()


def report(frame, jpeg: bytes) -> None:
    h, w = frame.shape[:2]
    brightness = float(frame.mean())
    print(f"  해상도  : {w}x{h}")
    print(f"  용량    : {len(jpeg) / 1024:.1f} KB")
    print(f"  평균밝기: {brightness:.1f}", end="")
    if brightness < DARK_THRESHOLD:
        print("  ⚠️ 거의 검은 화면입니다. 렌즈 캡·조명·노출을 확인하세요")
    else:
        print()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview", action="store_true",
                    help="전송하지 않고 last_capture.jpg 만 저장")
    ap.add_argument("--loop", type=float, metavar="SEC",
                    help="지정한 초 간격으로 반복 전송")
    ap.add_argument("--conf", type=float, default=0.9,
                    help="detection_confidence 값 (기본 0.9)")
    ap.add_argument("--index", type=int, default=CAMERA_INDEX,
                    help="카메라 번호 (/dev/videoN)")
    args = ap.parse_args()

    cap = open_camera(args.index)
    if cap is None:
        print(f"카메라를 열 수 없습니다 (/dev/video{args.index})")
        print("확인: ls /dev/video*  /  sudo usermod -aG video $USER 후 재로그인")
        sys.exit(1)

    try:
        count = 0
        while True:
            frame = grab(cap)
            if frame is None:
                print("프레임을 읽지 못했습니다")
                sys.exit(1)

            jpeg = encode(frame)
            cv2.imwrite("last_capture.jpg", frame)   # 눈으로 확인용

            count += 1
            print(f"\n[{count}] 촬영 완료")
            report(frame, jpeg)

            if args.preview:
                print("  --preview 모드 — 전송하지 않았습니다")
                print("  last_capture.jpg 를 열어 화질을 확인하세요")
                break

            event_id = sender.submit(jpeg, confidence=args.conf)
            print(f"  적재    : {event_id}")
            print(f"  스풀    : {sender.spool_depth()}건 (데몬이 전송)")

            if args.loop is None:
                break

            # event_id 가 촬영 시각(초 단위) 기반이므로 1초 미만 간격은 같은 ID 가 된다
            time.sleep(max(args.loop, 1.2))

    except KeyboardInterrupt:
        print("\n중단")
    finally:
        cap.release()


if __name__ == "__main__":
    main()