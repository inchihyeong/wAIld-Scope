# 젯슨 실행 이미지.
#
# ultralytics 공식 Jetson 이미지에 통신 의존성만 얹는다. 그 이미지가 ultralytics·torch·
# opencv·numpy·requests를 이미 담고 있어서 추가할 것은 paho-mqtt 하나뿐이다.
#
# TensorRT는 이 이미지에 없다 — `--runtime nvidia`가 호스트 것을 마운트해준다. 그래서
# 실행할 때 그 옵션을 빼면 엔진 로드가 실패한다.
#
#   docker build -t wildscope:latest .
#   docker run --rm --runtime nvidia --network host \
#     --user "$(id -u):$(id -g)" -e YOLO_CONFIG_DIR=/tmp -e HOME=/tmp \
#     --device /dev/video0 \
#     -v "$PWD":/workspace -w /workspace \
#     wildscope:latest python3 -m pipeline.main --relay
#
# --network host: Pi(192.168.10.1)의 /crops와 mosquitto에 붙어야 한다.
# --device /dev/video0: USB 카메라.
# --user: **빼면 안 된다.** 없으면 컨테이너가 root로 돌아서 crop·spool 산출물이 root 소유로
#   생기고, 호스트에서 지우려면 sudo가 필요해진다(실제로 그렇게 쌓인 적이 있다).
# YOLO_CONFIG_DIR·HOME=/tmp: --user로 돌리면 ultralytics가 기본 설정 경로에 쓸 수 없다.
FROM ultralytics/ultralytics:latest-jetson-jetpack6

COPY requirements.txt /tmp/requirements.txt
# pupil-apriltags는 aarch64 휠이 없어 소스 빌드로 간다. 이 이미지에 cmake가 없어서
# 먼저 넣는다 (apt보다 가볍다).
RUN python3 -m pip install --no-cache-dir cmake \
 && python3 -m pip install --no-cache-dir -r /tmp/requirements.txt

WORKDIR /workspace
