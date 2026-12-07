# Re-ID 임계값 보정 가이드

## ★ 임계값은 모델에 딸린 값이다

**코사인 유사도는 모델 간에 비교할 수 없다.** 같은 삵 사진으로 측정한 값이 이만큼 다르다 (2026-08-03, MDV6 crop 18장 / 개체 5마리).

| 모델 | POSITIVE 평균 | 같은 종 NEGATIVE 평균 | NEGATIVE 최대 |
| --- | --- | --- | --- |
| BioCLIP | 0.899 | 0.739 | 0.855 |
| **MegaDescriptor-L-384** | 0.568 | 0.138 | **0.361** |
| MiewID msv3 | 0.512 | 0.262 | 0.433 |

그래서 `REID_BACKEND`를 바꿀 때 임계값을 함께 옮기지 않으면 **개체 판정이 조용히 망가진다.** 에러가 나지 않고 결과만 틀린다.

실제로 그런 상태였다. 이전 기본값 `MATCH=0.85` / `NEW=0.65`는 **BioCLIP 스케일 값**인데(위 표에서 0.85가 BioCLIP의 POSITIVE·NEGATIVE 사이에 앉는다), Re-ID 모델 어느 쪽에도 맞지 않는다. msv3가 낸 가장 높은 포지티브 점수가 0.784여서 **0.85로는 어떤 사진도 MATCHED가 되지 않았다.**

## 현재 기본값 — MegaDescriptor-L-384 기준

```ini
MATCH_SIMILARITY_THRESHOLD=0.45
NEW_SIMILARITY_THRESHOLD=0.28
MIN_CANDIDATE_MARGIN=0.10
```

근거 분포 (POSITIVE 41쌍 / NEGATIVE 112쌍):

```text
positives  min 0.330  p25 0.478  p50 0.534  p75 0.664  max 0.834
negatives                        p50 0.133  p90 0.233  p99 0.279  max 0.361
```

- **MATCH 0.45** — 같은 종 네거티브 최고값(0.361)보다 0.089 위. 이 표본에서 오매칭 0이면서 포지티브 85%를 통과시킨다. 0.40으로 내리면 98%까지 올라가고 오매칭도 0이지만, 표본이 작고 아래 결정 원칙 2번이 정밀도를 우선하므로 여유를 남겼다.
- **NEW 0.28** — 네거티브 p99. 이 아래면 갤러리에 해당 개체가 없다고 봐도 된다.
- **MARGIN 0.10** — MegaDescriptor는 네거티브가 낮게(평균 0.138) 깔려서 진짜 top-1은 이보다 훨씬 크게 벌린다. 두 후보가 실제로 구분이 안 될 때만 작동한다.

`REID_BACKEND=miewid`로 되돌릴 경우 **MATCH 0.45 / NEW 0.32** 정도가 대응값이다. msv3의 네거티브가 0.433까지 올라가 MegaDescriptor보다 높다.

> 🔴 **위 값은 아직 잠정이다.** 측정에 쓴 포지티브 쌍이 전부 같은 촬영 세션이라, **인쇄물 촬영본이 받을 점수보다 후하게 나온 값**이다. 도메인이 바뀌면 포지티브가 내려가므로 리허설 실측으로 다시 잡아야 한다. 시연은 닫힌 2점 문제라서(패널 A는 MATCHED, 패널 B는 NEW) 두 값만 재면 임계값이 정해진다 — `시연장-구성-기획서.md` §9-2.

실제 야생동물의 자동 개체 판단에 사용하려면 종·카메라·주야간 조건을 포함한 라벨 데이터로 보정해야 한다.

이 가이드는 **어떤 임베딩 모델을 쓸지 이미 정해진 뒤** 임계값을 고르는 절차다. 모델 선택 자체는 [임베딩 모델 벤치마크](임베딩-모델-벤치마크.md)에서 다루며, 그 문서의 결론에 따라 현재는 어떤 종에도 자동 병합을 활성화하지 않는다.

## 입력 데이터

각 query 이미지에 대해 실제 gallery 검색이 반환한 후보 전체를 CSV로 기록한다. 형식은 [예시 CSV](../poc/reid-calibration.example.csv)와 같다.

| 컬럼 | 의미 |
| --- | --- |
| `query_id` | 평가 query 이미지 또는 관측 ID |
| `species` | canonical 종 코드 |
| `rank` | 해당 query의 gallery 후보 순위. 1부터 시작 |
| `animal_id` | 후보 전역 개체 ID |
| `similarity` | MiewID normalized-vector similarity |
| `is_true_identity` | 후보가 실제로 동일 개체인지 여부 |

동일 개체가 gallery에 없으면 해당 query의 모든 행을 `false`로 둔다. 이 경우만 진짜 `NEW` 사례다. 동일 개체가 lower rank에 있다면 retrieval/정책 오류까지 함께 측정할 수 있다.

## 실행

```bash
python poc/calibrate_reid_thresholds.py poc/reid-calibration.example.csv \
  --match-threshold 0.85 \
  --new-threshold 0.65 \
  --min-margin 0.10
```

출력의 핵심 지표는 다음과 같다.

- `auto_match_precision`: 자동 `MATCHED` 중 실제 Top-1이 동일 개체인 비율
- `auto_new_precision`: 자동 `NEW` 중 실제 gallery에 동일 개체가 없던 비율
- `review_rate`: 사람이 검토할 `UNCERTAIN` 비율
- `per_species_decisions`: 종별 자동 판단과 보류 수

## 결정 원칙

1. 전체 평균이 아니라 종·카메라·주야간별 지표를 우선 확인한다.
2. 잘못된 `MATCHED`가 가장 위험하므로 목표 정밀도를 먼저 정한다. 초기에는 자동화 범위를 줄이고 `UNCERTAIN`을 허용한다.
3. `NEW` 값은 단순히 낮게 잡지 않는다. 동일 개체가 화질·자세 차이로 낮은 similarity를 낼 수 있으므로 실제 gallery 부재 사례로 검증한다.
4. 모델 버전·taxonomy 버전·이미지 품질 기준이 바뀌면 같은 보정을 재실행한다.
5. 보정 결과와 선택한 환경 변수는 릴리스 문서에 함께 기록한다.
