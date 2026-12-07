#!/usr/bin/env bash
# 부팅 자동 시작 설치. 젯슨에서 `sudo scripts/install-systemd.sh`로 실행한다.
#
# 유닛 파일의 경로는 이 스크립트가 실제 저장소 위치로 치환해서 설치하므로,
# edge_ai/를 어디에 두든(~/wildscope-edge, ~/S15P11D103/edge_ai 등) 그대로 동작한다.
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
UNIT=wildscope-edge.service
UDEV_RULE=99-wildscope-camera.rules
TEMPLATE_PATH=/home/ssafy/wildscope-edge   # 유닛 파일에 적혀 있는 기본 경로

if [[ $EUID -ne 0 ]]; then
    echo "sudo로 실행할 것: sudo $0" >&2
    exit 1
fi

if ! docker image inspect wildscope:latest >/dev/null 2>&1; then
    echo "wildscope:latest 이미지가 없다. 먼저 빌드할 것:" >&2
    echo "  cd $REPO && docker build -t wildscope:latest ." >&2
    exit 1
fi

if [[ ! -f "$REPO/MDV6-yolov10-c.engine" ]]; then
    echo "경고: $REPO/MDV6-yolov10-c.engine 이 없다." >&2
    echo "      서비스가 모델 로드에서 실패하고 재시작을 반복한다." >&2
    echo "      README의 '모델 준비' 절차를 먼저 수행할 것." >&2
fi

sed "s|$TEMPLATE_PATH|$REPO|g" "$REPO/systemd/$UNIT" > "/etc/systemd/system/$UNIT"
chmod 644 "/etc/systemd/system/$UNIT"
# udev가 SYSTEMD_WANTS로 서비스를 띄우기 전에 새 유닛 정의를 읽혀둔다.
systemctl daemon-reload

# udev 규칙 — 카메라를 꽂는 순간 서비스를 띄우고, 노드 번호가 바뀌어도 유닛이 찾을 수
# 있도록 /dev/wildscope-cam 심링크를 만든다. 유닛이 이 심링크를 --device로 쓰므로
# **유닛만 설치하고 규칙을 빼면 카메라를 못 찾아 재시도만 반복한다.** 항상 같이 설치한다.
install -m 644 "$REPO/systemd/$UDEV_RULE" "/etc/udev/rules.d/$UDEV_RULE"
udevadm control --reload-rules
# 이미 꽂혀 있는 카메라에도 규칙을 적용한다(설치 시점에는 add 이벤트가 없으므로).
udevadm trigger --subsystem-match=video4linux --action=add
udevadm settle

if [[ -e /dev/wildscope-cam ]]; then
    echo "카메라 심링크 확인: /dev/wildscope-cam -> $(readlink -f /dev/wildscope-cam)"
elif compgen -G "/dev/video*" > /dev/null; then
    # 카메라는 꽂혀 있는데 심링크가 안 생겼다 = 규칙이 이 장치를 못 잡았다.
    # 이대로 재시작하면 유닛이 --device를 못 찾아 지금 잘 도는 서비스가 죽는다.
    # 재시작하지 않고 멈춘다 — 기존 서비스는 그대로 살아 있다.
    echo "오류: 카메라는 있는데(/dev/video*) /dev/wildscope-cam 이 안 생겼다." >&2
    echo "      udev 규칙이 이 장치를 못 잡았다. 서비스는 건드리지 않고 멈춘다." >&2
    echo "      진단: udevadm test /sys/class/video4linux/video0 2>&1 | grep -E 'SYMLINK|index'" >&2
    echo "      UVC(uvcvideo) 카메라가 아니면 $UDEV_RULE 의 매칭 조건을 고칠 것." >&2
    exit 1
else
    echo "경고: 카메라가 안 꽂혀 있다 — /dev/wildscope-cam 없음." >&2
    echo "      꽂으면 udev가 만들고 서비스가 저절로 뜬다." >&2
fi

systemctl enable "$UNIT"
systemctl restart "$UNIT"

echo
echo "설치 완료 (작업 경로: $REPO)"
echo "  systemctl status $UNIT"
echo "  journalctl -u wildscope-edge -f"
echo "  미리보기: http://$(hostname -I | awk '{print $1}'):8090/"
