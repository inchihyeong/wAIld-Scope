"""태그 관측을 Pi로 발행한다 (젯슨→파이 AprilTag 계약 §1, §3).

브로커가 없어도 인식·시각화는 계속 돌아야 하므로, 연결 실패는 예외가 아니라
경고로 처리하고 재연결은 paho의 자동 재연결에 맡긴다. 주행 제어가 이 값에
매달려 있지만, 끊긴 링크를 젯슨이 대신 판단해서 메워주면 안 된다 — Pi가
0.3초 미수신을 감지해 정지·코스팅으로 처리하는 것이 계약이다(§3).
"""

import json
import logging

from apriltag_nav import config

logger = logging.getLogger(__name__)


class MqttPublisher:
    """MQTT 발행기. retain은 쓰지 않는다 — 재접속 시 과거 관측을 소비하면
    Pi가 오래된 태그 위치로 주행할 수 있다(§1)."""

    def __init__(self, host: str | None = None, port: int | None = None):
        import paho.mqtt.client as mqtt  # 브로커 없이 돌릴 때는 의존성도 필요 없게 지연 import

        self._host = host or config.MQTT_HOST
        self._port = port or config.MQTT_PORT
        self._client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2)
        self._client.on_connect = self._on_connect
        self._client.on_disconnect = self._on_disconnect

        try:
            # connect_async + loop_start: 브로커가 아직 없어도 진행하고, 뜨면 붙는다
            self._client.connect_async(self._host, self._port, config.MQTT_KEEPALIVE_S)
            self._client.loop_start()
            logger.info("MQTT %s:%d 연결 시도 중", self._host, self._port)
        except OSError as exc:
            logger.warning("MQTT 연결 실패 (%s) — 발행 없이 계속한다", exc)

    def _on_connect(self, client, userdata, flags, reason_code, properties=None):
        if reason_code == 0:
            logger.info("MQTT 연결됨 %s:%d", self._host, self._port)
        else:
            logger.warning("MQTT 연결 거부 (code=%s)", reason_code)

    def _on_disconnect(self, client, userdata, flags, reason_code, properties=None):
        # 연결이 끊겨도 프레임 처리는 계속한다. Pi가 미수신을 감지해 대응한다.
        logger.warning("MQTT 연결 끊김 (code=%s) — 재연결을 시도한다", reason_code)

    def publish(self, topic: str, payload: dict, qos: int = 0):
        self._client.publish(topic, json.dumps(payload, ensure_ascii=False), qos=qos, retain=False)

    def publish_apriltag(self, payload: dict):
        self.publish(config.MQTT_TOPIC_APRILTAG, payload, config.MQTT_QOS_APRILTAG)

    def publish_status(self, payload: dict):
        self.publish(config.MQTT_TOPIC_STATUS, payload, 0)

    def close(self):
        self._client.loop_stop()
        self._client.disconnect()
