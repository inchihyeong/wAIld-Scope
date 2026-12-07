# 외부 GPU 추론 배포 가이드

## 책임 경계

`gpu_service` 컨테이너는 전달받은 crop마다 다음 두 모델 작업만 수행한다.

1. BioCLIP으로 설정된 canonical 종 라벨의 점수를 계산한다.
2. MiewID-msv2로 L2 정규화된 Re-ID 특징 벡터 하나를 만든다.

Core AI가 전달한 임시 S3 HTTPS URL을 받아 모델 응답을 반환한다. `animal_id`를 할당하거나, 기존 gallery와 벡터를 비교하거나, DB에 쓰거나, 이미지를 보관하지 않는다. 이들은 Core AI의 책임이다.

## 실측 리소스 요구량

RTX 4070 Laptop(8 GB)에서 컨테이너 안의 실제 모델을 올려 측정한 값이다. 측정은 서비스의 모델 클래스를 그대로 호출해 `torch.cuda` 통계를 읽는 방식으로 수행했다. 구성은 `REID_BACKEND=megadescriptor`(기본값) 기준이다.

| batch | peak reserved | 잔여 | BioCLIP | Re-ID | 요청 합계 |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 가중치만 | 4,680 MiB | — | — | — | — |
| 1 | 4,834 MiB | 3,354 MiB | 110 ms | 78 ms | 188 ms |
| 3 | 5,184 MiB | 3,004 MiB | 283 ms | 260 ms | 543 ms |
| **5** (`MAX_IMAGES_PER_REQUEST`) | **5,732 MiB** | 2,456 MiB | 449 ms | 443 ms | **893 ms** |

| 항목 | 값 |
| --- | --- |
| VRAM | 가중치 4.7 GB, 운영 상한(batch 5) peak **5.7 GB** |
| 최소 GPU | **8 GB** — 6 GB는 batch 5에서 여유가 없다 |
| 모델 캐시 | 약 5.9 GB — bioclip-2.5-vith14 3.7 GB + MegaDescriptor-L-384 1.8 GB + 나머지 |
| 디스크 | 30 GB 이상 (이미지 약 10 GB + 모델 캐시 + 여유) |
| 모델 로드 | 약 39초 (가중치가 캐시된 상태) |

- **배치 크기가 VRAM에 영향을 준다.** batch 1 → 5에서 peak가 4,834 → 5,732 MiB로 약 900 MiB 늘어난다. MegaDescriptor-L-384가 384px 입력의 Swin 계열이라 활성값이 가중치 여유분을 넘어선다. 상한을 넘겨 한 번에 18장을 넣으면 7,420 MiB까지 올라가 8 GB에서 잔여가 768 MiB밖에 남지 않았다. `MAX_IMAGES_PER_REQUEST`를 올릴 때는 VRAM을 함께 재야 한다.
- 두 모델 모두 dtype을 지정하지 않아 **fp32로 올라간다.** 정밀도를 낮추면 VRAM이 줄지만 임베딩 값이 달라져 기존 gallery와 비교할 수 없게 된다. 바꾸려면 gallery 시딩 전에 결정하고 `EMBEDDING_PREPROCESS_VERSION`을 함께 올린다.
- 처리량은 병목이 아니다. Uvicorn worker가 1개이고 Core Worker도 1개이므로 요청은 사실상 직렬로 처리되며, 5장 요청이 약 0.9초다. `EXTERNAL_GPU_TIMEOUT_SECONDS=60`에 크게 미치지 않는다.
- `REID_BACKEND=miewid`로 되돌리면 수치가 달라진다. MiewID-msv3(EfficientNetV2, 440px) 기준 가중치 4,408 MiB이고 batch 1→5에서 peak가 2 MiB만 늘어 배치 영향이 거의 없었다.

`POST /v1/models/warmup`과 `MODEL_WARMUP_ON_START`는 **모델 로드만 수행하고 forward pass를 돌리지 않는다.** CUDA 커널이 예열되지 않으므로 첫 실제 요청은 초기화 지연을 겪는다. 지연이 문제가 되는 상황에서는 배포 후 더미 관측 1건을 흘려 둔다.

## GPU 호스트에서 시작하기

GPU 호스트에는 Docker Compose v2, 지원되는 NVIDIA driver, NVIDIA Container Toolkit이 필요하다. `gpu_service/` 디렉터리에서 아래를 실행한다.

Vast.ai처럼 인스턴스 자체가 컨테이너인 환경은 Compose를 쓸 수 없다. [GPU 서비스 Vast.ai 배포 절차](GPU-Vast.ai-배포-절차.md)를 따른다.

```bash
cp .env.example .env
# .env 편집: GPU_API_KEY를 설정하고 MIEWID_MODEL_REVISION을 고정한다.
docker compose up --build -d
```

실제 모델을 처음 시작하면 모델 가중치를 named volume `gpu_model_cache`에 내려받는다. `MODEL_WARMUP_ON_START=true`이면 CUDA와 두 모델의 로딩이 모두 성공하기 전까지 컨테이너는 준비 상태가 되지 않는다. 컨테이너 하나에 Uvicorn worker를 둘 이상 실행하지 않는다. worker마다 GPU 모델 사본을 별도로 로드하기 때문이다. 처리량이 더 필요하면 내부 load balancer 뒤에 GPU 컨테이너를 추가한다.

사설 네트워크에서 준비 상태를 확인한다.

```bash
curl http://GPU_HOST:8081/health
```

주요 기대 필드는 `status: "ready"`, `cuda_available: true`, `embedding_dimension: 2152`다.

## Core AI 연결

Core AI Worker에 동일한 API secret과 벡터 차원을 설정한다.

```dotenv
INFERENCE_PROVIDER=http
EXTERNAL_GPU_BASE_URL=http://GPU_HOST:8081
EXTERNAL_GPU_API_KEY=the-same-secret-as-GPU_API_KEY
EXTERNAL_GPU_TIMEOUT_SECONDS=60
EMBEDDING_DIMENSION=2152
```

GPU endpoint는 private으로 유지한다. 공개 주소보다 VPC 전용 load balancer/security group이 적합하다. `GPU_API_KEY`는 서비스 간 확인 수단일 뿐 네트워크 격리나 TLS를 대체하지 않는다. 운영에서는 HTTPS로 제공하고 `.env`를 커밋하지 말고 secret manager를 사용한다.

`ALLOWED_URL_HOST_SUFFIXES=amazonaws.com`은 GPU 서버가 임의의 URL을 다운로드하지 못하게 한다. 로컬 S3 호환 서비스를 쓴다면 해당 환경의 정확한 hostname suffix를 추가한다. 운영에서 이 설정을 비워 두지 않는다.

## 모델·taxonomy 릴리스 규칙

MiewID는 공개 연동에서 `trust_remote_code=True`로 로드되는 Hugging Face custom code를 사용한다. 운영 릴리스 전에 `MIEWID_MODEL_REVISION`을 검토한 commit SHA로 고정하고, 같은 릴리스 라벨을 `MIEWID_MODEL_VERSION`에 기록한다. 활성 버전은 모든 Core AI 분석 결과와 함께 저장된다.

현재 검증에 사용된 `conservationxlabs/miewid-msv3` 리비전은 `4f1d7f2b521149e5fe34bb85f377248ce9971a7d`다. 기본값 `main`을 그대로 두면 상류가 움직였을 때 저장된 벡터와 새 벡터를 비교할 수 없게 된다.

`BIOCLIP_SPECIES_LABELS_JSON`은 분류기의 닫힌 후보 목록이다. 표시 전용 라벨이 아니라 Core AI가 기대하는 canonical 종 값(예: `asiatic_black_bear`)을 포함해야 한다. 시연 또는 모델 릴리스 동안 목록을 고정한다. 후보 목록이 바뀌면 confidence 점수의 의미도 바뀐다.

후보 목록을 변경할 때는 `SPECIES_TAXONOMY_VERSION`도 새 릴리스 값으로 올리고 Core AI의 같은 환경 변수와 일치시킨다. GPU는 이 값을 모든 추론 응답에 반환하며, Core AI는 값이 다르면 결과를 저장하지 않는다. Jetson의 로컬 종 코드는 Core AI의 `EDGE_SPECIES_MAPPING_JSON`으로 canonical 값에 매핑하고 원문은 Bronze payload에 보존한다.

## Re-ID 확장 참고

MiewID-msv2는 2,152차원 벡터를 반환한다. Core AI는 정규화된 전체 벡터를 ClickHouse `reid_identity_embeddings`에 저장하고, 시연 gallery에서는 정확한 L2 Top-K 검색을 사용한다. 정규화 벡터에서는 이 순위가 cosine similarity 순위와 같다.

gallery가 지연 시간 목표를 넘어서면, exact 검색을 기준으로 Recall@3와 매칭 결정 일치도를 측정한 뒤 ClickHouse `vector_similarity('hnsw', 'L2Distance', 2152)` index를 추가한다. 전체 특징, 모델 버전, 종 partitioning은 그대로 유지하므로 identity 정책을 바꾸지 않고 근사 index를 도입할 수 있다.
