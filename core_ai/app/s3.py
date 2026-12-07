import boto3
from botocore.config import Config

from app.config import get_settings


class S3ImageLocator:
    def __init__(self) -> None:
        self.settings = get_settings()
        self._client = None

    @property
    def client(self):
        if self._client is None:
            region = self.settings.aws_region

            self._client = boto3.client(
                "s3",
                region_name=region,
                endpoint_url=f"https://s3.{region}.amazonaws.com",
                config=Config(
                    signature_version="s3v4",
                    s3={
                        "addressing_style": "virtual",
                    },
                ),
            )

        return self._client

    def presigned_get_url(self, s3_key: str) -> str:
        return self.client.generate_presigned_url(
            ClientMethod="get_object",
            Params={
                "Bucket": self.settings.s3_bucket,
                "Key": s3_key,
            },
            ExpiresIn=self.settings.presigned_url_ttl_seconds,
        )

    def s3_uri(self, s3_key: str) -> str:
        return f"s3://{self.settings.s3_bucket}/{s3_key}"