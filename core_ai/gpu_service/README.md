# 추론 모델 서빙 (GPU Inference Service)

Core Worker가 보낸 이미지(S3 presigned URL)를 받아 추론 결과만 돌려주는
**무상태 HTTP 서비스**입니다. 데이터베이스에 접근하지 않으며, 결과 저장과
판정 정책(threshold, `MATCHED`/`NEW`/`UNCERTAIN`)은 전부 Core AI 쪽
책임입니다. 그래서 이 서비스는 아무 때나 재시작·교체·수평 확장해도
파이프라인 상태를 깨뜨리지 않습니다.

| 모델 | 출력 | 용도 |
| --- | --- | --- |
| BioCLIP 2.5 (ViT-H/14) | 종 Top-K 확률 + 1,024차원 이미지 임베딩 | 종 분류. 임베딩은 추후 re-scoring용으로 저장만 |
| **MegaDescriptor-L-384** (기본) | 1,536차원 L2 정규화 임베딩 | 개체 식별(Re-ID) 벡터 검색 |
| MiewID-msv3 (대체) | 2,152차원 L2 정규화 임베딩 | 위와 동일. `REID_BACKEND=miewid`로 전환 |

Re-ID 백엔드는 `REID_BACKEND`로 고릅니다(`megadescriptor` | `miewid`).
2026-08-03 삵 crop 실측에서 MegaDescriptor가 오매칭 0 기준으로 같은 개체 쌍 98%를
잡아(miewid msv3는 73%) 기본값이 되었습니다. 다만 두 가지를 알고 써야 합니다.

- **CC BY-NC-4.0 — 비상업 전용입니다.** 상용 요구가 생기면 `miewid`로 되돌려야 하고,
  그래서 두 백엔드를 코드에 함께 남겨 뒀습니다.
- **아직 검증되지 않은 순위입니다.** 그 측정의 positive 쌍이 전부 같은 세션이라
  scene-confound 검사를 돌릴 수 없었습니다. 인쇄 패널 촬영본으로 재측정해야 합니다.

갤러리는 `embedding_model`로 파티션되므로 백엔드를 바꿔도 기존 벡터가 깨지지는
않습니다. 대신 **닿을 수 없게 되므로 전환 후 갤러리를 다시 시딩**해야 합니다.

종 확률은 설정된 라벨 집합에 대한 softmax입니다 — 라벨 목록이 바뀌면 같은
사진의 값이 전부 달라지므로, 라벨 변경은 반드시 taxonomy 버전 bump와 함께
갑니다 (아래 "Core AI와의 잠금 값").

## 요구사항

- CUDA GPU 호스트 (Vast.ai 같은 외부 VM 포함)
- **VRAM 최소 8 GB** — 가중치 4.7 GB, `MAX_IMAGES_PER_REQUEST=5` 기준 peak
  5.7 GB입니다. MegaDescriptor는 배치가 커지면 VRAM도 늘어나므로 상한을 올릴
  때는 다시 재야 합니다 (실측 근거는
  [배포·확장 가이드](../docs/GPU-추론-배포-확장-가이드.md)의 "실측 리소스 요구량")
- **디스크 30 GB 이상** — 이미지 약 10 GB + 모델 캐시 약 5.9 GB + 여유
- 최초 기동 시 Hugging Face에서 모델을 내려받습니다 — 네트워크와 디스크
  여유가 필요합니다
- 공개 인터넷에 직접 노출하지 않습니다 — 사설/VPN 주소로만 서비스합니다

## 빠른 시작

```bash
cd gpu_service
cp .env.example .env      # GPU_API_KEY와 모델 revision을 설정
docker compose up --build -d
curl http://localhost:8081/health
```

`/health`에서 다음을 확인합니다.

- `status=ready` — 모델 로드 완료
- CUDA 사용 가능 여부
- embedding dimension — BioCLIP `1024` / Re-ID: MegaDescriptor `1536` · MiewID `2152`
- `reid_model_version` — 지금 실제로 로드된 Re-ID 모델. 갤러리 파티션 키와 같은 값

## API 개요

| 메서드·경로 | 용도 |
| --- | --- |
| `POST /v1/infer/observation` | 이미지 URL 목록 → 이미지별 종 Top-K + 임베딩 |
| `POST /v1/models/warmup` | 모델 예열 (배포 직후 첫 요청 지연 방지) |
| `GET /health` | 모델·CUDA 상태, embedding dimension |

- 인증: `Authorization: Bearer <GPU_API_KEY>`
- 요청·응답 형식, 오류 코드, timeout 규칙의 정본은
  [GPU 추론 HTTP 계약](../docs/GPU-추론-HTTP-계약.md)입니다.

## Core AI 연결

Core 쪽 `.env`에 설정합니다.

```dotenv
INFERENCE_PROVIDER=http
EXTERNAL_GPU_BASE_URL=<이 서비스의 사설/VPN 주소>
EXTERNAL_GPU_API_KEY=<GPU_API_KEY와 동일한 값>
```

로컬 Windows Docker 호스트에서는 `http://host.docker.internal:8081`을 쓸 수
있습니다. Core는 이미지 바이트가 아니라 S3 presigned URL을 보내므로, 이
서비스에서 S3 객체 주소에 대한 아웃바운드 HTTPS가 가능해야 합니다.

## Core AI와의 잠금 값

아래 값은 Core AI 설정과 **반드시 함께** 움직여야 합니다. 한쪽만 바꾸면
데이터가 조용히 어긋납니다.

| 값 | 규칙 |
| --- | --- |
| `SPECIES_TAXONOMY_VERSION` | Core와 GPU가 같은 값이어야 합니다. 라벨 목록이 바뀌면 함께 bump |
| `BIOCLIP_SPECIES_LABELS_JSON` | 종 라벨 목록. 바꾸면 같은 사진의 confidence 스케일이 전부 변합니다 |
| `REID_BACKEND` | Core의 `EMBEDDING_DIMENSION`과 함께 바꿔야 합니다. 전환 후 갤러리 재시딩 필요 |
| embedding dimension | Core `EMBEDDING_DIMENSION`(1536, megadescriptor 기준) · `BIOCLIP_EMBEDDING_DIMENSION`(1024)과 lockstep |
| `EMBEDDING_PREPROCESS_VERSION` | 크로핑·전처리가 바뀌면 bump — 다르게 전처리된 벡터는 서로 비교할 수 없습니다 |

## 문서

| 문서 | 내용 |
| --- | --- |
| [GPU 추론 HTTP 계약](../docs/GPU-추론-HTTP-계약.md) | 요청·응답 형식, 인증, 오류 |
| [GPU 배포·확장 가이드](../docs/GPU-추론-배포-확장-가이드.md) | 배포, 스케일링, 실측 리소스 요구량, 운영 규칙 |
| [Vast.ai 배포 절차](../docs/GPU-Vast.ai-배포-절차.md) | Vast.ai 인스턴스 배포와 EC2 SSH 터널 연결 |
| [임베딩 모델 벤치마크](../docs/임베딩-모델-벤치마크.md) | 모델 선정 근거와 검증 결과 |
| [Re-ID 임계값 보정 가이드](../docs/Re-ID-임계값-보정-가이드.md) | threshold 보정 절차 |
