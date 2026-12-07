# GPU 서비스 Vast.ai 배포 절차

`gpu_service`를 Vast.ai 인스턴스에 올리고, AWS EC2의 Core AI와 사설 경로로
연결하는 절차다. 일반적인 GPU 호스트 배포는
[GPU 추론 배포·확장 가이드](GPU-추론-배포-확장-가이드.md)를 따르고, 이
문서는 Vast.ai에서 달라지는 부분만 다룬다.

## 1. 왜 별도 절차가 필요한가

Vast.ai 인스턴스는 그 자체가 Docker 컨테이너다. 공식 문서는 "instances run
as Linux Docker containers. Your template (or CLI command) controls most of the
parameters to the underlying `docker create` call"라고 명시한다. 여기서 세
가지 제약이 파생된다.

| 제약 | 결과 |
| --- | --- |
| 컨테이너 안에서 `docker compose`를 쓸 수 없다 (DinD·privileged 미보장) | `gpu_service` 이미지를 레지스트리에 올려 직접 실행한다 |
| SSH·Jupyter launch mode는 이미지의 entrypoint를 **대체한다** | Dockerfile의 `CMD`가 실행되지 않으므로 onstart 스크립트에 실행 명령을 넣는다 |
| VPC·사설 네트워킹이 없고, 노출 포트에 TLS·인증이 없다 | 서비스를 루프백에만 바인딩하고 SSH 터널로만 접근한다 |

`Dockerfile`의 `EXPOSE 8080`도 주의한다. Vast.ai는 이미지의 `EXPOSE`를
자동으로 공개 포트 매핑으로 만든다. 별도 설정을 하지 않아도 외부 포트가
열리므로, 루프백 바인딩(§4)으로 무력화한다.

## 2. 실측 요구사항

RTX 4070 Laptop(8 GB)에서 실제 모델을 올려 측정한 값이다. 측정 방법과
전체 수치는 [GPU 추론 배포·확장 가이드](GPU-추론-배포-확장-가이드.md)의
"실측 리소스 요구량"을 참고한다.

| 항목 | 값 | 비고 |
| --- | --- | --- |
| VRAM | 가중치 4.7 GB, batch 5 peak **5.7 GB** | `REID_BACKEND=megadescriptor` 기준. 배치가 커지면 함께 늘어난다 |
| 최소 GPU | **8 GB 이상** | 6 GB는 batch 5에서 여유가 없다 |
| 모델 캐시 | 약 5.9 GB | bioclip-2.5-vith14 3.7 GB + MegaDescriptor-L-384 1.8 GB + 나머지 |
| **디스크** | **30~40 GB** | 이미지 + 모델 캐시 + 여유 |
| 요청 지연 | 5장 약 0.9초 | 모델 로드는 약 39초 |

**디스크는 인스턴스 생성 시 확정되며 이후 변경할 수 없다**(Vast.ai 문서:
"This allocation is static and cannot be changed after creation"). 부족하면
인스턴스를 다시 만들어야 하고 모델을 다시 내려받는다. 넉넉하게 잡는다.

지역은 **아시아**로 고른다. 이미지 전송 구간은 Core AI ↔ S3가 아니라
**GPU ↔ S3**이며, 다운로드가 순차적이고 요청마다 커넥션을 새로 맺기
때문에([`image_loader.py`](../gpu_service/app/image_loader.py)) 이 구간의
RTT가 그대로 지연으로 누적된다. S3가 `ap-northeast-2`이므로 GPU도 가까이
둔다.

## 3. 이미지 준비

Vast.ai가 끌어갈 수 있는 레지스트리에 이미지를 올린다.

```bash
cd core_ai/gpu_service
docker compose build                     # gpu_service-gpu-inference:latest

docker tag gpu_service-gpu-inference:latest \
  <REGISTRY>/<NAMESPACE>/waildscope-gpu:<TAG>
docker push <REGISTRY>/<NAMESPACE>/waildscope-gpu:<TAG>
```

- 태그에 `latest`를 쓰지 않는다. 인스턴스를 다시 만들 때 다른 이미지가
  올라오면 임베딩 재현성이 깨진다.
- 비공개 레지스트리를 쓰면 Vast.ai 인스턴스 설정에 자격 증명을 넣는다.
- 업로드가 부담되면 대안으로 `pytorch/pytorch:2.5.1-cuda12.4-cudnn9-runtime`
  으로 인스턴스를 만들고 onstart에서 `requirements.txt`(패키지 9개) 설치와
  `app/` 배치를 수행할 수 있다. 다만 인스턴스를 만들 때마다 반복된다.

## 4. 인스턴스 생성

| 항목 | 값 |
| --- | --- |
| 이미지 | §3에서 push한 태그 |
| Launch mode | **SSH** (터널을 쓰므로 필수) |
| 지역 | 아시아 |
| GPU | VRAM 6 GB 이상 |
| 디스크 | 30~40 GB (생성 후 변경 불가) |

환경 변수는 `gpu_service/.env.example`의 값을 그대로 넣되 아래만 바꾼다.

```dotenv
GPU_API_KEY=<충분히 긴 랜덤 값>
REID_BACKEND=megadescriptor
ALLOWED_URL_HOST_SUFFIXES=amazonaws.com
```

`REID_BACKEND`는 Core AI의 `EMBEDDING_DIMENSION`과 반드시 함께 맞춘다
(`megadescriptor` 1536, `miewid` 2152). gallery는 임베딩 모델로 파티션되므로
백엔드를 바꾸면 기존 벡터에 닿을 수 없게 되고, 전환 후 gallery를 다시 시딩해야
한다. `miewid`로 되돌릴 경우 `MIEWID_MODEL_REVISION`을 `main`으로 두지 않고
검토한 SHA(`4f1d7f2b521149e5fe34bb85f377248ce9971a7d`)로 고정한다.

MegaDescriptor-L-384는 **CC BY-NC-4.0**이다. 비상업 용도로만 쓸 수 있고,
상용 요구가 생기면 `miewid`로 되돌려야 한다.

`SPECIES_TAXONOMY_VERSION`은 Core AI와 **동일한 값**이어야 한다. 다르면
Core가 추론 결과를 저장하지 않는다.

### onstart 스크립트

SSH launch mode가 이미지의 `CMD`를 대체하므로 실행 명령을 여기에 넣는다.

```bash
#!/bin/bash
set -euo pipefail
cd /service
nohup uvicorn app.main:app --host 127.0.0.1 --port 8080 --workers 1 \
  > /var/log/gpu-inference.log 2>&1 &
```

- **`--host 127.0.0.1`이 핵심이다.** Docker의 포트 포워딩은 컨테이너 IP로
  향하므로, 루프백에만 바인딩하면 `EXPOSE`가 만든 공개 매핑에 아무것도
  걸리지 않는다. SSH는 컨테이너 내부로 들어오므로 터널에서는 정상 동작한다.
- worker는 1개를 유지한다. worker마다 GPU 모델 사본을 따로 로드한다.
- 첫 기동은 모델 4.1 GB를 내려받으므로 수 분간 응답하지 않는다
  (`MODEL_WARMUP_ON_START=true`). 진행 상황은 위 로그 파일에서 확인한다.

## 5. EC2 → Vast.ai SSH 터널

인스턴스의 IP Port Info에서 SSH 접속 정보를 확인한다
(`<공개IP>:<외부포트> -> 22/tcp` 형식). 공개 IP는 여러 인스턴스가 공유하며
외부 포트는 무작위로 배정된다.

EC2에 systemd 유닛으로 올린다.

```ini
# /etc/systemd/system/gpu-tunnel.service
[Unit]
Description=SSH tunnel to Vast.ai GPU inference service
After=network-online.target
Wants=network-online.target

[Service]
User=ubuntu
Environment=AUTOSSH_GATETIME=0
ExecStart=/usr/bin/autossh -M 0 -N \
  -o ServerAliveInterval=30 -o ServerAliveCountMax=3 \
  -o ExitOnForwardFailure=yes -o StrictHostKeyChecking=accept-new \
  -L 172.17.0.1:8081:127.0.0.1:8080 \
  -p <VAST_SSH_PORT> root@<VAST_HOST>
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```bash
sudo apt-get install -y autossh
sudo systemctl enable --now gpu-tunnel
```

**터널이 끊기면 추론이 전부 실패한다.** `autossh`와 `Restart=always`로
자동 복구를 걸어 두고, 시연 전에는 `systemctl status gpu-tunnel`을 확인한다.

### 바인딩 주소를 172.17.0.1로 두는 이유

Core AI는 EC2에서 컨테이너로 돌고, `host.docker.internal`은 Docker
Desktop(Windows·macOS) 전용이라 리눅스에서는 기본으로 해석되지 않는다.
`core_ai/docker-compose.yml`에 `extra_hosts` 설정도 없다. 도커 브리지의 호스트
주소(`172.17.0.1`)에 바인딩하면 compose를 수정하지 않고 컨테이너에서 닿는다.

compose를 고칠 수 있다면 아래가 더 명시적이다. 이 경우 터널은
`-L 172.17.0.1:8081:...` 대신 호스트 루프백에 바인딩해도 된다.

```yaml
# core-api / core-worker
extra_hosts:
  - "host.docker.internal:host-gateway"
```

## 6. Core AI 설정 (EC2)

```dotenv
INFERENCE_PROVIDER=http
EXTERNAL_GPU_BASE_URL=http://172.17.0.1:8081
EXTERNAL_GPU_API_KEY=<Vast.ai의 GPU_API_KEY와 동일>
EXTERNAL_GPU_TIMEOUT_SECONDS=60

AWS_REGION=ap-northeast-2
S3_BUCKET=<실제 버킷>

EMBEDDING_DIMENSION=1536          # REID_BACKEND=megadescriptor 기준
SPECIES_TAXONOMY_VERSION=wildlife-core-v1
```

AWS 자격 증명은 **EC2 인스턴스 역할로 해결한다.** compose가
`AWS_ACCESS_KEY_ID: ${AWS_ACCESS_KEY_ID:-}`로 빈 문자열을 넣지만, 빈 값은
예외 없이 다음 provider로 넘어가므로 IMDS의 역할 자격 증명이 정상적으로
해석된다(검증 완료). 역할에는 대상 버킷의 `s3:GetObject`가 필요하다.
presigned URL은 서명 주체의 권한을 물려받는다.

## 7. 연결 확인

```bash
# EC2에서 — 터널과 GPU 상태
curl -s http://172.17.0.1:8081/health
```

다음을 확인한다.

- `status: "ready"`, `cuda_available: true`
- `embedding_dimension`이 Core AI의 `EMBEDDING_DIMENSION`과 일치 (megadescriptor 1536)
- `species_taxonomy_version`이 Core AI 설정과 **동일**
- `reid_model_version`이 의도한 백엔드와 일치 (`BVRA/MegaDescriptor-L-384`)

그다음 관측 1건을 흘려 end-to-end를 확인한다. taxonomy나 임베딩 차원이
어긋나면 Core가 결과를 거부하므로, 여기서 걸리면 §4·§6의 잠금 값을 대조한다.

## 8. 운영 주의사항

- **인스턴스를 파기하면 모델 캐시가 사라진다.** 다시 만들면 4.1 GB를 또
  내려받는다. 시연 기간에는 인스턴스를 유지한다.
- **S3 egress 비용이 발생한다.** GPU가 AWS 밖이라 이미지 다운로드가 전부
  인터넷 송신이다. 시연 규모(수백 MB)는 무시할 수 있지만 대량 재분석은
  체감된다.
- **`GPU_API_KEY`는 강한 값을 쓴다.** 루프백 바인딩으로 노출을 막았어도
  다중 방어로 유지한다. 문서가 지적하듯 API 키는 네트워크 격리나 TLS를
  대체하지 않는다.
- 리전을 아시아로 잡지 못했다면 `DOWNLOAD_TIMEOUT_SECONDS`를 10초 정도로
  낮춘다. 이미지당 20초 × 5장이 Core의 `EXTERNAL_GPU_TIMEOUT_SECONDS=60`을
  넘어서, Core가 먼저 타임아웃하고 재시도하는 동안 GPU는 계속 일하는 상태가
  된다.

## 9. 폴백

Vast.ai 인스턴스나 터널에 문제가 생기면 `EXTERNAL_GPU_BASE_URL`만 바꿔
로컬 GPU로 전환한다. VRAM 요구가 4.6 GB라 노트북급 8 GB GPU에서도 동작한다.

```dotenv
# 로컬 Docker Desktop 호스트에서 gpu_service를 직접 실행할 때
EXTERNAL_GPU_BASE_URL=http://host.docker.internal:8081
```

이 경로는 Core AI도 같은 호스트에서 돌 때만 유효하다. 시연처럼 실패 지점을
줄여야 하는 상황에서는 Core AI와 GPU를 같은 호스트에 두는 구성이 가장
안전하다. 그러면 인터넷 의존은 S3 한 구간만 남는다.

## 참고

- [Vast.ai — Docker Execution Environment](https://docs.vast.ai/guides/instances/docker-environment)
- [Vast.ai — Networking & Ports](https://docs.vast.ai/guides/instances/connect/networking)
