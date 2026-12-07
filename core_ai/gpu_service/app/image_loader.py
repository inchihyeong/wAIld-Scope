from io import BytesIO
from urllib.parse import urlparse

import httpx
from PIL import Image, UnidentifiedImageError

from app.config import Settings


class ImageDownloadError(ValueError):
    """An image URL was invalid, unsafe, too large, or not decodable."""


class PresignedImageLoader:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings

    def _validate_url(self, source_url: str) -> None:
        parsed = urlparse(source_url)
        hostname = (parsed.hostname or "").lower()
        if parsed.scheme != "https":
            raise ImageDownloadError("only HTTPS presigned image URLs are accepted")
        if not hostname:
            raise ImageDownloadError("image URL is missing a hostname")
        suffixes = self.settings.allowed_host_suffixes
        is_allowed_host = any(
            hostname == suffix or hostname.endswith(f".{suffix}") for suffix in suffixes
        )
        if suffixes and not is_allowed_host:
            raise ImageDownloadError("image URL host is not in ALLOWED_URL_HOST_SUFFIXES")

    def load(self, source_url: str) -> Image.Image:
        self._validate_url(source_url)
        try:
            with httpx.Client(
                timeout=self.settings.download_timeout_seconds,
                follow_redirects=False,
            ) as client:
                with client.stream("GET", source_url) as response:
                    response.raise_for_status()
                    content_length = response.headers.get("content-length")
                    if content_length and int(content_length) > self.settings.max_download_bytes:
                        raise ImageDownloadError("image exceeds MAX_DOWNLOAD_BYTES")
                    chunks: list[bytes] = []
                    received = 0
                    for chunk in response.iter_bytes():
                        received += len(chunk)
                        if received > self.settings.max_download_bytes:
                            raise ImageDownloadError("image exceeds MAX_DOWNLOAD_BYTES")
                        chunks.append(chunk)
        except ImageDownloadError:
            raise
        except (httpx.HTTPError, ValueError) as error:
            raise ImageDownloadError("unable to download image from its presigned URL") from error

        payload = b"".join(chunks)
        try:
            with Image.open(BytesIO(payload)) as probe:
                width, height = probe.size
                if width * height > self.settings.max_image_pixels:
                    raise ImageDownloadError("decoded image exceeds MAX_IMAGE_PIXELS")
                probe.verify()
            with Image.open(BytesIO(payload)) as source:
                return source.convert("RGB")
        except ImageDownloadError:
            raise
        except (UnidentifiedImageError, OSError, ValueError) as error:
            raise ImageDownloadError("downloaded file is not a valid image") from error
