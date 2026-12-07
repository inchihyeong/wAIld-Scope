"""카메라 내부 파라미터 캘리브레이션 (체스보드).

AprilTag의 거리·방위각은 전부 카메라 내부 파라미터에서 유도되므로, 이 값이 틀리면
태그 인식은 되는데 거리만 조용히 틀린다. 실주행 전에 반드시 한 번 실행해서
apriltag_nav/config.py의 CAMERA_PARAMS를 실측값으로 교체할 것.

사용법:
  1. 체스보드 패턴을 인쇄해 평평한 판에 붙인다 (기본: 내부 코너 9x6).
  2. 인쇄된 한 칸을 자로 재서 --square 에 넣는다 (m 단위). 이 값이 틀리면 거리가
     그 비율만큼 통째로 틀어진다 — 프린터가 임의로 축소하는 일이 흔하다.
  3. python calibrate.py --auto  실행 후, 보드를 여러 각도·거리로 천천히 움직인다.
     (--auto 없이 실행하면 SPACE로 직접 캡처)
  4. ESC 또는 목표 장수 도달 시 결과 출력 -> config.py에 반영.
"""

import argparse
import math
import time

import cv2
import numpy as np

from apriltag_nav import config
from apriltag_nav.camera import open_capture

# 정면만 찍으면 초점거리와 왜곡이 서로 상쇄돼 해가 결정되지 않는다. 기울어진 장면을
# 최소 이 비율만큼 확보한다.
TILT_THRESHOLD = 0.08       # 마주보는 변 길이 비의 로그값. 0.5m 거리에서 대략 15도 기울기
OBLIQUE_QUOTA = 0.5         # 전체 중 기울어진 장면이 차지해야 하는 최소 비율

# 움직이는 중에 담으면 모션 블러와 롤링 셔터 때문에 코너가 몇 px씩 밀리고, 그만큼
# 재투영 오차가 올라간다. 프레임 간 코너 이동이 이 값 미만일 때만 담는다.
STILL_THRESHOLD_PX = 2.0

# 이 값을 넘는 장면은 코너 위치가 잘못 잡힌 것으로 보고 버린 뒤 다시 계산한다.
# 한두 장만 튀어도 전체 RMS가 크게 나빠지기 때문.
OUTLIER_ERROR_PX = 1.0


def _pose_metrics(corners, cols: int, rows: int) -> tuple[np.ndarray, float, float]:
    """보드의 화면상 (중심, 크기, 기울기)를 뽑는다.

    기울기는 마주보는 변의 길이 비(원근 단축)로 잰다 — 정면이면 1.0(로그 0)이고,
    비스듬할수록 커진다.
    """
    grid = corners.reshape(rows, cols, 2)
    top = np.linalg.norm(grid[0, -1] - grid[0, 0])
    bottom = np.linalg.norm(grid[-1, -1] - grid[-1, 0])
    left = np.linalg.norm(grid[-1, 0] - grid[0, 0])
    right = np.linalg.norm(grid[-1, -1] - grid[0, -1])

    pts = corners.reshape(-1, 2)
    center = pts.mean(axis=0)
    span = float(np.ptp(pts, axis=0).max())
    tilt = max(abs(math.log(max(top, 1e-6) / max(bottom, 1e-6))),
               abs(math.log(max(left, 1e-6) / max(right, 1e-6))))
    return center, span, tilt


def _is_new_pose(center, span, accepted, frame_w: int) -> bool:
    """이미 잡은 장면과 충분히 다른 자세인지 본다.

    같은 자세만 여러 장 모으면 장수만 늘고 정확도는 오르지 않는다.
    """
    for prev_center, prev_span, _ in accepted:
        moved = np.linalg.norm(center - prev_center) > frame_w * 0.10
        resized = abs(span - prev_span) / max(prev_span, 1.0) > 0.15
        if not (moved or resized):
            return False
    return True


def _per_view_errors(obj_points, img_points, rvecs, tvecs, K, dist) -> np.ndarray:
    """장면별 재투영 오차(px). 어느 장면이 문제인지 보려면 전체 RMS만으로는 알 수 없다."""
    errors = []
    for objp, imgp, rvec, tvec in zip(obj_points, img_points, rvecs, tvecs):
        projected, _ = cv2.projectPoints(objp, rvec, tvec, K, dist)
        diff = projected.reshape(-1, 2) - imgp.reshape(-1, 2)
        errors.append(float(np.sqrt((diff ** 2).sum(axis=1).mean())))
    return np.array(errors)


def _calibrate_with_outlier_rejection(obj_points, img_points, image_size):
    """캘리브레이션 후, 오차가 큰 장면을 버리고 다시 계산한다.

    코너를 잘못 잡은 장면이 한두 장 섞이면 전체 RMS가 크게 나빠진다. 그 장면들을
    빼고 재계산하는 편이 남은 장면으로 얻는 값보다 정확하다.
    """
    rms, K, dist, rvecs, tvecs = cv2.calibrateCamera(obj_points, img_points, image_size, None, None)
    errors = _per_view_errors(obj_points, img_points, rvecs, tvecs, K, dist)
    print("\n장면별 재투영 오차(px): " + " ".join(f"{e:.2f}" for e in errors))

    limit = max(OUTLIER_ERROR_PX, 2.0 * float(np.median(errors)))
    keep = [i for i, e in enumerate(errors) if e <= limit]
    if len(keep) == len(errors) or len(keep) < 6:
        return rms, K, dist, 0

    rms2, K2, dist2, _, _ = cv2.calibrateCamera(
        [obj_points[i] for i in keep], [img_points[i] for i in keep], image_size, None, None
    )
    dropped = len(errors) - len(keep)
    if rms2 >= rms:
        print(f"  (오차 {limit:.2f}px 초과 {dropped}장을 빼고 재계산했으나 개선되지 않아 원래 값을 쓴다)")
        return rms, K, dist, 0
    print(f"  -> 오차 {limit:.2f}px 초과 {dropped}장을 버리고 재계산: RMS {rms:.2f} -> {rms2:.2f}px")
    return rms2, K2, dist2, dropped


def _report_sanity(rms: float, fx: float, fy: float, cx: float, cy: float,
                   dist: np.ndarray, image_size: tuple[int, int], tilts: list[float]):
    """결과가 물리적으로 말이 되는지 검사한다.

    자세 다양성이 부족하면 계산은 성공하지만 값이 조용히 엉뚱하게 나온다 —
    그대로 쓰면 거리가 전부 틀리므로 여기서 반드시 걸러야 한다.
    """
    w, h = image_size
    diag_px = math.hypot(w, h)
    f_avg = (fx + fy) / 2
    dfov = math.degrees(2 * math.atan(diag_px / (2 * f_avg)))
    hfov = math.degrees(2 * math.atan(w / (2 * fx)))

    print(f"\n계산된 화각: 대각 {dfov:.1f}도, 수평 {hfov:.1f}도 (사양: 대각 {config.SPEC_DIAGONAL_FOV_DEG:.1f}도)")

    problems = []
    if rms >= 1.0:
        problems.append(f"재투영 오차 {rms:.2f}px — 1.0 미만이어야 한다")
    if abs(dfov - config.SPEC_DIAGONAL_FOV_DEG) > 8.0:
        problems.append(
            f"화각이 사양(대각 {config.SPEC_DIAGONAL_FOV_DEG:.0f}도)과 {abs(dfov - config.SPEC_DIAGONAL_FOV_DEG):.0f}도 차이 — "
            "초점거리가 잘못 나왔다"
        )
    if abs(fx - fy) / max(fx, fy) > 0.05:
        problems.append(f"fx({fx:.0f})와 fy({fy:.0f}) 차이가 5%를 넘는다 — 정상 렌즈에서는 거의 같아야 한다")
    k = dist.ravel()
    if abs(k[0]) > 1.0 or (len(k) > 1 and abs(k[1]) > 5.0):
        problems.append(f"왜곡 계수가 비정상적으로 크다 (k1={k[0]:.2f}, k2={k[1]:.2f})")
    oblique = sum(1 for t in tilts if t >= TILT_THRESHOLD)
    if oblique < len(tilts) * OBLIQUE_QUOTA:
        problems.append(f"기울어진 장면이 {oblique}/{len(tilts)}장뿐이다 — 정면 위주로 찍으면 값이 결정되지 않는다")

    if problems:
        print("\n!! 이 결과는 신뢰할 수 없다. config.py에 반영하지 말 것 !!")
        for p in problems:
            print(f"  - {p}")
        print("\n카메라를 보드에 대해 30~45도로 비스듬히 기울여가며 다시 촬영할 것.")
        print("(위치·거리만 바꾸고 정면으로만 찍으면 초점거리와 왜곡이 서로 상쇄돼 해가 결정되지 않는다)")
    else:
        print("\n검사 통과 — 아래 값을 config.py에 반영해도 된다.")
    return not problems


def run(source: int | str, cols: int, rows: int, square_size_m: float, target_shots: int,
        auto: bool = False, interval_s: float = 0.8):
    pattern = (cols, rows)

    # 체스보드 한 칸의 실제 크기를 반영한 3D 좌표 (z=0 평면)
    objp = np.zeros((rows * cols, 3), np.float32)
    objp[:, :2] = np.mgrid[0:cols, 0:rows].T.reshape(-1, 2) * square_size_m

    obj_points, img_points = [], []
    criteria = (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 30, 0.001)

    # 실행 시(main.py)와 같은 방식·해상도로 연다 — 내부 파라미터는 해상도에 비례하므로
    # 다른 해상도로 캘리브레이션하면 그 값을 쓸 수 없다.
    cap = open_capture(source)

    print(f"체스보드({cols}x{rows} 내부코너)를 여러 각도·거리로 비추세요.")
    print("!! 카메라(또는 보드)를 30~45도로 비스듬히 기울여가며 찍을 것 — 정면 위주로 찍으면")
    print("   초점거리와 렌즈 왜곡이 서로 상쇄돼 값이 엉뚱하게 나온다 !!")
    if auto:
        print(f"자동 캡처 모드 — 천천히 움직이면 알아서 담습니다. ESC=종료. 목표 {target_shots}장")
    else:
        print(f"SPACE=캡처, ESC=종료. 목표 {target_shots}장")

    image_size = None
    accepted_poses: list[tuple[np.ndarray, float, float]] = []
    last_shot_at = 0.0
    oblique_needed = int(target_shots * OBLIQUE_QUOTA)
    prev_corners = None
    try:
        while len(obj_points) < target_shots:
            ok, frame = cap.read()
            if not ok:
                break

            # 흑백 소스(녹화 영상·이미지 시퀀스)는 이미 1채널로 들어온다
            gray = frame if frame.ndim == 2 else cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
            image_size = gray.shape[::-1]
            found, corners = cv2.findChessboardCorners(gray, pattern, None)

            now = time.monotonic()
            take = False
            tilt = 0.0
            motion = float("inf")
            oblique_count = sum(1 for _, _, t in accepted_poses if t >= TILT_THRESHOLD)
            hint = "READY" if found else "no board"
            if found:
                center, span, tilt = _pose_metrics(corners, cols, rows)
                # 직전 프레임과 코너가 얼마나 움직였는지 — 움직이는 중이면 블러가 섞인다
                if prev_corners is not None and prev_corners.shape == corners.shape:
                    motion = float(np.linalg.norm(
                        corners.reshape(-1, 2) - prev_corners.reshape(-1, 2), axis=1).mean())
                # 남은 장수로 기울기 할당량을 못 채우게 되면, 정면 장면은 더 받지 않는다
                remaining = target_shots - len(obj_points)
                need_oblique = (oblique_needed - oblique_count) >= remaining

                if auto:
                    if now - last_shot_at < interval_s:
                        hint = "READY (wait)"
                    elif need_oblique and tilt < TILT_THRESHOLD:
                        hint = "TILT THE CAMERA MORE"
                    elif not _is_new_pose(center, span, accepted_poses, image_size[0]):
                        hint = "MOVE / TILT - too similar"
                    elif motion > STILL_THRESHOLD_PX:
                        hint = "HOLD STILL"
                    else:
                        take = True
                else:
                    hint = "READY - press SPACE"
            prev_corners = corners if found else None

            display = frame.copy() if frame.ndim == 3 else cv2.cvtColor(frame, cv2.COLOR_GRAY2BGR)
            if found:
                cv2.drawChessboardCorners(display, pattern, corners, found)
            cv2.putText(display, f"{len(obj_points)}/{target_shots}  {hint}",
                        (20, 40), cv2.FONT_HERSHEY_SIMPLEX, 0.8,
                        (0, 255, 0) if found else (0, 0, 255), 2)
            cv2.putText(display, f"tilt {tilt:.2f} (need >{TILT_THRESHOLD:.2f})   oblique {oblique_count}/{oblique_needed}",
                        (20, 75), cv2.FONT_HERSHEY_SIMPLEX, 0.6,
                        (0, 255, 0) if tilt >= TILT_THRESHOLD else (0, 165, 255), 2)
            if found:
                cv2.putText(display, f"motion {motion:.1f}px (need <{STILL_THRESHOLD_PX:.1f})",
                            (20, 105), cv2.FONT_HERSHEY_SIMPLEX, 0.6,
                            (0, 255, 0) if motion <= STILL_THRESHOLD_PX else (0, 165, 255), 2)
            cv2.imshow("calibration", display)

            key = cv2.waitKey(1) & 0xFF
            if key == 27:
                break
            if take or (key == 32 and found):
                refined = cv2.cornerSubPix(gray, corners, (11, 11), (-1, -1), criteria)
                obj_points.append(objp.copy())
                img_points.append(refined)
                center, span, tilt = _pose_metrics(refined, cols, rows)
                accepted_poses.append((center, span, tilt))
                last_shot_at = now
                print(f"  캡처 {len(obj_points)}/{target_shots}  (기울기 {tilt:.2f})")
    finally:
        cap.release()
        cv2.destroyAllWindows()

    if len(obj_points) < 5:
        print(f"캡처 {len(obj_points)}장 — 너무 적어 캘리브레이션을 건너뜁니다 (최소 5장, 권장 15장 이상).")
        return

    rms, camera_matrix, dist_coeffs, dropped = _calibrate_with_outlier_rejection(
        obj_points, img_points, image_size
    )

    fx, fy = camera_matrix[0, 0], camera_matrix[1, 1]
    cx, cy = camera_matrix[0, 2], camera_matrix[1, 2]

    print(f"\n재투영 오차(RMS): {rms:.4f} px  (1.0 미만이면 양호)")
    print(f"해상도: {image_size[0]}x{image_size[1]}  "
          f"(캡처 {len(obj_points)}장, 사용 {len(obj_points) - dropped}장)")
    if (image_size[0], image_size[1]) != (config.FRAME_WIDTH, config.FRAME_HEIGHT):
        print(f"!! config의 실행 해상도({config.FRAME_WIDTH}x{config.FRAME_HEIGHT})와 다르다 — "
              "카메라가 요청을 거부했다. 이 값은 그대로 쓸 수 없다.")

    ok = _report_sanity(rms, fx, fy, cx, cy, dist_coeffs, image_size,
                        [t for _, _, t in accepted_poses])

    print("\napriltag_nav/config.py에 반영할 값:\n")
    print("CAMERA_CALIBRATED = True")
    print(f"FRAME_WIDTH = {image_size[0]}")
    print(f"FRAME_HEIGHT = {image_size[1]}")
    print(f"CAMERA_PARAMS = ({fx:.2f}, {fy:.2f}, {cx:.2f}, {cy:.2f})")
    print(f"\n왜곡 계수(참고): {dist_coeffs.ravel()}")
    if not ok:
        print("\n(위 검사에서 걸렸으므로 이 값은 반영하지 말 것)")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", default=0)
    ap.add_argument("--cols", type=int, default=9, help="체스보드 가로 내부 코너 수")
    ap.add_argument("--rows", type=int, default=6, help="체스보드 세로 내부 코너 수")
    ap.add_argument("--square", type=float, default=0.025, help="체스보드 한 칸 실제 길이(m)")
    ap.add_argument("--shots", type=int, default=15)
    ap.add_argument("--auto", action="store_true", help="SPACE 없이 자동 캡처 (보드를 움직이기만 하면 됨)")
    ap.add_argument("--interval", type=float, default=0.8, help="자동 캡처 최소 간격(초)")
    args = ap.parse_args()

    source = int(args.source) if str(args.source).isdigit() else args.source
    run(source, args.cols, args.rows, args.square, args.shots, args.auto, args.interval)
