# 외부 GPU 추론 계약

GPU 서비스는 상태를 갖지 않는다. `animal_id`를 할당하거나 운영 DB를
조회하거나 ClickHouse에 쓰면 안 된다. 이 정책은 Core AI가 소유한다.

## 요청

`POST /v1/infer/observation`

```json
{
  "event_id": "a8cf0d78-19ec-4bec-b7cc-01dc7ca0c8e3",
  "images": [
    {
      "image_id": "0",
      "s3_url": "https://...short-lived-presigned-url...",
      "quality_score": 0.91,
      "captured_at": "2026-07-20T14:32:10.735+09:00"
    }
  ],
  "tasks": ["species_classification", "reid_embedding"]
}
```

## 응답

```json
{
  "species_model_version": "imageomics/bioclip-2.5-vith14",
  "reid_model_version": "BVRA/MegaDescriptor-L-384",
  "species_taxonomy_version": "wildlife-core-v1",
  "images": [
    {
      "image_id": "0",
      "quality_score": 0.91,
      "predictions": [
        {"species": "dog", "confidence": 0.95},
        {"species": "wild_boar", "confidence": 0.02}
      ],
      "embedding": [0.01, -0.02],
      "reid_embedding": {
        "model": "BVRA/MegaDescriptor-L-384",
        "dimension": 1536,
        "preprocess_version": "raw-rgb-v1",
        "vector": [0.01, -0.02]
      },
      "bioclip_embedding": {
        "model": "imageomics/bioclip-2.5-vith14",
        "dimension": 1024,
        "preprocess_version": "raw-rgb-v1",
        "vector": [0.03, -0.01]
      }
    }
  ]
}
```

`species_taxonomy_version`은 `BIOCLIP_SPECIES_LABELS_JSON`의 canonical 후보 목록 릴리스다. Core AI의 `SPECIES_TAXONOMY_VERSION`과 다르면 결과를 거절한다. 이 서비스는 Re-ID 특징 추출기이며 `animal_id`를 부여하거나 `MATCHED`/`NEW` 판단을 하지 않는다.

### 임베딩 필드

모델마다 벡터 공간·차원·전처리가 다르므로, 벡터만으로는 나중에 무엇과 비교해도 되는지 알 수 없다. 그래서 각 벡터는 `model`, `dimension`, `preprocess_version`을 함께 전달하고 Core AI는 이 세 값을 벡터와 같이 저장한다. `preprocess_version`은 크롭·여백 제거 방식이 바뀔 때 올린다. 다르게 전처리된 벡터는 서로 비교할 수 없기 때문이다.

| 필드 | 의미 |
| --- | --- |
| `embedding` | 최초 계약의 Re-ID 벡터. 구 클라이언트 호환용으로 유지한다. |
| `reid_embedding` | 개체 식별에 사용하는 벡터. L2 정규화되며, `dimension`은 백엔드가 정한다(`REID_BACKEND`). Core AI는 이 값을 고정하지 않고 벡터 길이가 선언과 같은지만 본다. |
| `bioclip_embedding` | 종 분류와 같은 forward pass에서 나오는 이미지 특징. `BIOCLIP_EMBEDDING_ENABLED=false`면 생략된다. |

BioCLIP 임베딩은 **개체 판단에 쓰지 않는다.** 개 검증 세트에서 서로 다른 코기 두 마리(0.757)를 같은 코기 두 장(0.561)보다 높게 평가했다. 추가 GPU 비용이 없으므로 나중에 재채점할 수 있도록 저장만 한다. 근거는 [임베딩 모델 벤치마크](임베딩-모델-벤치마크.md)에 있다.

`/health`는 `bioclip_embedding_enabled`, `bioclip_embedding_dimension`, `embedding_preprocess_version`을 함께 보고하므로, Core AI를 배포하기 전에 어떤 필드가 오는지 확인할 수 있다.

## 서비스 구현

`gpu_service/`는 이 계약을 구현한 배포 가능한 서비스다.

- 종 분류: 공식 `pybioclip` custom-label 분류기와 prompt ensemble을 통해, 설정된 `BIOCLIP_SPECIES_LABELS_JSON` taxonomy에 대한 [BioCLIP 2.5 Huge](https://huggingface.co/imageomics/bioclip-2.5-vith14) zero-shot 점수를 반환한다. 확률과 이미지 임베딩은 **한 번의 배치 인코딩**에서 함께 얻는다. `pybioclip`의 `predict()`는 확률만 필요할 때도 이미지를 다시 인코딩하므로, 임베딩을 함께 반환해도 추가 연산이 없다.
- 개체 특징: `REID_BACKEND`가 고르는 임베더를 실행한다. 각 모델의 요구 전처리를 그대로 따른다.

  | `REID_BACKEND` | 모델 | 입력 | 차원 | 라이선스 |
  | --- | --- | --- | --- | --- |
  | `megadescriptor` (기본) | [MegaDescriptor-L-384](https://huggingface.co/BVRA/MegaDescriptor-L-384) | 384 x 384 | 1536 | **CC BY-NC-4.0 (비상업)** |
  | `miewid` | [MiewID-msv3](https://huggingface.co/conservationxlabs/miewid-msv3) | 440 x 440 | 2152 | 미표기 |

  두 벡터 공간은 서로 호환되지 않는다. msv2와 msv3도 차원은 같지만 공간이 다르다.
- 이미지: 짧은 수명의 S3 presigned HTTPS URL만 다운로드한다. GPU 서비스는 S3 자격증명이 필요 없으며 MySQL이나 ClickHouse에 접근하지 않는다.

MiewID는 Hugging Face custom code를 사용하므로, 그 백엔드를 쓸 때는 운영 배포 전 `MIEWID_MODEL_REVISION`을 고정하고 검토해야 한다. Core AI는 벡터 검색이나 기록 전에 응답 벡터의 길이를 검증하며, `dimension`이 실제 벡터 길이와 다르면 요청 전체를 거절한다. 그런 벡터는 자기 것이 아닌 모델 키로 저장되어 gallery를 조용히 오염시킨다.

## Re-ID 모델 변경 시

Core AI의 gallery는 `embedding_model`로 파티션되고 후보 검색도 같은 값으로 필터링한다. 따라서 `REID_BACKEND`나 모델 버전을 바꾸면 **기존 벡터와는 매칭이 일어나지 않는다.** 모델이 섞이지 않는다는 점에서 의도된 동작이지만, 운영 데이터가 쌓인 뒤라면 실질적으로 gallery 초기화이므로 재임베딩 계획이 필요하다.

**차원은 따라온다.** `REID_BACKEND`에서 유도하므로 env를 고칠 필요가 없다. 예전 `GPU_REID_EMBEDDING_DIMENSION`·`EMBEDDING_DIMENSION`이 남아 있어도 무시된다 — 차원은 모델의 속성이지 독립적인 설정값이 아니고, 어긋날 수 있는 설정은 배포를 깨는 용도로만 쓰였다.

**임계값도 모델에 딸린 값이다.** 코사인 유사도는 모델 간 비교가 불가능해서, `MATCH_SIMILARITY_THRESHOLD`·`NEW_SIMILARITY_THRESHOLD`를 함께 옮기지 않으면 개체 판정이 에러 없이 틀린다. 실측값과 근거는 [Re-ID 임계값 보정 가이드](Re-ID-임계값-보정-가이드.md)에 있다.

`gpu_service/.env`는 gitignore 대상이며 코드 기본값을 덮어쓴다. 모델을 교체할 때 `.env.example`만 고치면 실제 서비스는 바뀌지 않으므로 `.env`도 함께 갱신하고 `/health`의 `reid_model_version`으로 확인한다.
