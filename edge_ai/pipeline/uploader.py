"""Phase 6 출력 — crop 이미지를 라즈베리파이로 업로드한다.

젯슨-라즈베리 내부 통신 명세서 §4. `POST http://192.168.50.1:8080/crops`에
multipart/form-data로 올리고, Pi가 저장한 경로(`stored_path`)를 돌려받는다. 그 경로를
관측 데이터의 `local_path`에 그대로 쓴다.

S3에는 직접 올리지 않는다 — 외부 전송은 Pi가 담당한다(§1 역할 경계). 이전 구현은
Jetson이 S3 키를 만들어 직접 올리는 구조였는데, 그 방식은 폐기됐다.
"""

import abc
import logging
import os
import time

import requests

from pipeline import config

logger = logging.getLogger(__name__)


class CropUploadError(Exception):
    """이 이미지는 포기한다(영구 실패). 관측의 images 목록에서 제외된다."""


class CropUploader(abc.ABC):
    @abc.abstractmethod
    def upload(self, jpeg_bytes: bytes, track_id: int, image_index: int) -> str:
        """업로드하고 Pi가 저장한 경로를 반환한다. 영구 실패 시 CropUploadError."""
        raise NotImplementedError


class PiCropUploader(CropUploader):
    """명세 §4 구현.

    응답별 처리가 다르다.
      200 -> stored_path 반환
      400 -> 필수 파트 누락·JPEG 아님 등. **재시도하지 않고 이 이미지를 포기한다**
      507 -> disk full. 백오프 재시도(1s 시작, 2배, 최대 30s, 트랙당 최대 5회)

    재시도 횟수는 **트랙 단위**로 공유한다. 이미지마다 5회씩 주면 5장이면 25회가 되어
    트랙 하나가 관측 발행을 몇 분씩 붙잡는다.
    """

    def __init__(self, url: str = config.CROP_UPLOAD_URL, timeout_s: float = config.UPLOAD_TIMEOUT_S):
        self.url = url
        self.timeout_s = timeout_s
        self._retries_used: dict[int, int] = {}

    def begin_track(self, track_id: int):
        """트랙 단위 재시도 예산을 초기화한다."""
        self._retries_used[track_id] = 0

    def end_track(self, track_id: int):
        self._retries_used.pop(track_id, None)

    def _budget_left(self, track_id: int) -> int:
        return config.CROP_MAX_RETRIES_PER_TRACK - self._retries_used.get(track_id, 0)

    def upload(self, jpeg_bytes: bytes, track_id: int, image_index: int) -> str:
        backoff = config.CROP_RETRY_BASE_S
        while True:
            try:
                resp = requests.post(
                    self.url,
                    files={"file": (f"{track_id}_{image_index:02d}.jpg", jpeg_bytes, "image/jpeg")},
                    data={"track_id": str(track_id), "image_index": str(image_index)},
                    timeout=self.timeout_s,
                )
            except requests.RequestException as exc:
                # 네트워크 오류는 507과 같은 일시 장애로 본다 (링크 복구를 기대할 수 있다)
                if self._budget_left(track_id) <= 0:
                    raise CropUploadError(f"네트워크 실패, 재시도 예산 소진: {exc}") from exc
                self._retries_used[track_id] = self._retries_used.get(track_id, 0) + 1
                logger.warning("crop 업로드 네트워크 실패 -> %.1fs 후 재시도 (%s)", backoff, exc)
                time.sleep(backoff)
                backoff = min(backoff * 2, config.CROP_RETRY_MAX_S)
                continue

            if resp.status_code == 200:
                stored_path = self._read_stored_path(resp)
                logger.info("crop 업로드 성공: track=%d idx=%d -> %s", track_id, image_index, stored_path)
                return stored_path

            if resp.status_code == 400:
                # 재시도해도 같은 결과다. 이 이미지만 버리고 나머지는 계속 올린다.
                raise CropUploadError(f"400 (payload 오류, 재시도 안 함): {resp.text[:200]}")

            if resp.status_code == 507:
                if self._budget_left(track_id) <= 0:
                    raise CropUploadError("507 disk full, 재시도 예산 소진")
                self._retries_used[track_id] = self._retries_used.get(track_id, 0) + 1
                logger.warning("crop 업로드 507(disk full) -> %.1fs 후 재시도", backoff)
                time.sleep(backoff)
                backoff = min(backoff * 2, config.CROP_RETRY_MAX_S)
                continue

            # 명세에 없는 상태 코드. 일시 장애일 수 있으니 예산 안에서만 재시도한다.
            if self._budget_left(track_id) <= 0:
                raise CropUploadError(f"status={resp.status_code}, 재시도 예산 소진")
            self._retries_used[track_id] = self._retries_used.get(track_id, 0) + 1
            logger.warning("crop 업로드 예상 밖 status=%s -> %.1fs 후 재시도", resp.status_code, backoff)
            time.sleep(backoff)
            backoff = min(backoff * 2, config.CROP_RETRY_MAX_S)

    @staticmethod
    def _read_stored_path(resp: requests.Response) -> str:
        try:
            stored_path = resp.json().get("stored_path")
        except ValueError as exc:
            raise CropUploadError("200이지만 JSON이 아니다") from exc
        if not stored_path:
            # local_path 없이 관측을 발행하면 Pi가 파일을 못 찾아 그 이미지를 버린다(§5.3).
            raise CropUploadError("200이지만 stored_path가 비어 있다")
        return stored_path


class LocalMockUploader(CropUploader):
    """테스트용. Pi 없이 파이프라인을 돌릴 때 쓴다. Pi의 저장 규칙
    `<track_id>_<NN>.jpg`(§4.1)을 그대로 흉내낸다."""

    def __init__(self, root_dir: str = "pipeline/mock_crops"):
        self.root_dir = root_dir

    def upload(self, jpeg_bytes: bytes, track_id: int, image_index: int) -> str:
        os.makedirs(self.root_dir, exist_ok=True)
        name = f"{track_id}_{image_index:02d}.jpg"
        path = os.path.join(self.root_dir, name)
        with open(path, "wb") as f:
            f.write(jpeg_bytes)
        logger.info("LocalMockUploader: %s (%d bytes)", path, len(jpeg_bytes))
        return path


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    print("uploader 모듈 단독 테스트 (LocalMockUploader)")
    up = LocalMockUploader(root_dir="pipeline/_mock_crops_test")
    path = up.upload(b"fake-jpeg", track_id=86260, image_index=1)
    assert path.endswith("86260_01.jpg"), path
    assert os.path.exists(path)
    print(f"저장 확인: {path}")

    import shutil
    shutil.rmtree("pipeline/_mock_crops_test", ignore_errors=True)
    print("모든 검증 통과")
