# 개체(Individual) API 백엔드 구현 요청

> **대상**: `java_backend/` 담당자
> **작성 배경**: 개체 관리 페이지 / 최근 탐지 피드에서 "새 개체로 등록" 클릭 시
> `ENDPOINT_NOT_FOUND`(404, "요청한 경로를 찾을 수 없습니다") 발생.
> 원인은 프론트는 이미 완성돼 있는데 **`/api/v1/individuals` 관련 API가 백엔드에 아직 없기 때문**입니다.
> (`java_backend/src/main/java` 전체에 `individual` 도메인 패키지·컨트롤러가 없는 것을 확인함)
>
> 이 문서는 프론트 코드가 실제로 기대하는 요청/응답을 기준으로 작성했습니다.
> `docs/API_SPEC.md` 6장(개체)이 이미 있지만 **일부 항목이 현재 프론트 구현과 다릅니다** —
> 차이점은 5장에 따로 정리했으니 계약의 최종 기준은 **이 문서 4장**으로 봐주세요.

---

## 1. 좋은 소식 — 테이블은 이미 있습니다

`animal_individuals` 테이블이 이미 존재하고, 다른 도메인이 이미 조인해서 쓰고 있습니다.

- `java_backend/src/main/resources/mapper/DetectionMapper.xml:140,195,319` — 감지 목록/상세/CSV export에서
  `LEFT JOIN animal_individuals ai ON ai.id = d.individual_id` 로 `label`, `nickname`을 이미 가져오고 있음.
- `java_backend/src/main/resources/mapper/DashboardMapper.xml:45-50` — 대시보드 요약 카운트에서
  `ai.team_id`, `ai.deleted_at`, `ai.status <> 'MERGED'` 조건으로 이미 카운트하고 있음.

즉 최소한 아래 컬럼은 이미 존재하는 것으로 확인됩니다: `id`, `team_id`, `label`, `nickname`, `status`, `deleted_at`.
**새 테이블을 만드는 작업이 아니라, 이 테이블에 대한 CRUD API(컨트롤러/서비스/매퍼)만 없는 상태**입니다.
(단, `species`, `seen_count`, `first_seen_at`, `last_seen_at`, `merged_into_id`, `created_at`, `updated_at` 같은
나머지 컬럼이 실제로 다 있는지는 `schema.sql` 원본(저장소 밖 설계 문서)에서 확인이 필요합니다 — 아래 3장 참고.)

---

## 2. 왜 생기는 에러인지 (프론트 쪽 확인 내역)

- 등록 버튼: [react_frontend/src/components/DetectionModal.tsx:73-98](../react_frontend/src/components/DetectionModal.tsx) `handleRegisterIndividual()` (최근 탐지 피드 모달)
- 개체 관리 페이지: [react_frontend/src/pages/Individuals.tsx](../react_frontend/src/pages/Individuals.tsx)
- API 클라이언트: [react_frontend/src/api/individuals.ts](../react_frontend/src/api/individuals.ts) — 아래 5개 함수가 전부 `/api/v1/individuals`를 호출하는데 백엔드에 매핑이 없어 스프링이 `ENDPOINT_NOT_FOUND`(404)를 반환합니다.

프론트는 API 스펙(구 6장)에 맞춰 미리 구현해뒀지만, 백엔드 쪽 착수가 아직 안 된 상태로 보입니다
(`java_backend/CLAUDE.md` 도메인 표에도 "개체 식별(re-ID) — 2차"로 순서가 뒤로 되어 있습니다).

---

## 3. 착수 전에 확인해야 할 것

1. **`animal_individuals` 테이블의 전체 컬럼 목록**을 `docs/schema.sql`(원본 설계 문서, 이 저장소 밖 `C:\ssafy\workspace\docs\`에 있다고 `CLAUDE.md`에 명시됨)에서 확인해주세요. 아래 4장은 프론트가 필요로 하는 필드를 기준으로 작성했고, 없는 컬럼이 있다면 `ALTER TABLE`이 필요합니다(`CLAUDE.md`의 "DDL 적용 시 주의" 참고 — `CREATE TABLE IF NOT EXISTS`라 기존 테이블엔 자동 반영 안 됨).
2. **권한 범위** — `docs/API_SPEC.md` 0.3 표에 "개체 라벨 수정"은 OWNER/MANAGER/MEMBER **전원 허용**으로 이미 명시돼 있습니다. 개체 생성·병합·닉네임 수정·상태 확정도 동일하게 **팀원 전체 허용**으로 구현하면 됩니다(로봇 등록처럼 MANAGER 이상으로 제한하지 않음). 팀 소속 검증만 하면 됩니다.
3. **`label` 자동 채번 규칙** — `species`별로 `deer_1`, `deer_2`, `deer_3`... 형식(로봇의 `robot-%03d` 채번과 동일한 패턴, `RobotService.nextRobotUid()` 참고). 같은 팀·같은 종 내에서 순번을 매기면 됩니다.

---

## 4. 필요한 API 4개 (프론트 실제 계약 기준)

공통 규약(`docs/API_SPEC.md` 0.1~0.2 응답 봉투, 에러 코드)을 그대로 따릅니다.
Base path: `/api/v1/individuals`

### 4.1 `GET /api/v1/individuals` — 목록 (페이지네이션 있음 ⚠️)

프론트 호출: [api/individuals.ts:36-51](../react_frontend/src/api/individuals.ts) `getIndividuals()`

| 쿼리 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `teamId` | long | O | |
| `species` | string | X | 종 필터 |
| `status` | `CONFIRMED` \| `UNCONFIRMED` | X | 상태 필터 (`MERGED`는 목록에서 항상 제외) |
| `q` | string | X | ID(`label`) 또는 종 이름 검색 |
| `page` / `size` | int | X | 기본 0 / 24 |

**응답 200** — `PageResponse<T>` 형태 (감지 목록과 동일한 페이징 봉투, `global/common/PageResponse.java` 재사용)
```json
{
  "items": [
    {
      "id": 31,
      "species": "water_deer",
      "label": "deer_3",
      "nickname": "뿔 갈라진 고라니",
      "status": "CONFIRMED",
      "seenCount": 17,
      "firstSeenAt": "2026-06-20T22:10:00Z",
      "lastSeenAt": "2026-07-22T01:21:44Z"
    }
  ],
  "page": 0,
  "size": 24,
  "totalElements": 143,
  "totalPages": 6,
  "hasNext": true
}
```
`MERGED` 상태 개체는 이 목록에서 항상 제외합니다(`WHERE status <> 'MERGED'`, 대시보드 매퍼와 동일 조건).

---

### 4.2 `POST /api/v1/individuals` — 생성

프론트 호출: [DetectionModal.tsx:77-82](../react_frontend/src/components/DetectionModal.tsx) `createIndividual()`

**요청**
```json
{
  "teamId": 1,
  "species": "water_deer",
  "nickname": "뿔 갈라진 고라니",
  "detectionId": 4821
}
```
| 필드 | 타입 | 필수 | 비고 |
|---|---|---|---|
| `teamId` | long | O | |
| `species` | string | O | |
| `nickname` | string | X | ≤100자 |
| `detectionId` | long | X | 주면 그 감지를 즉시 이 개체에 연결(`detections.individual_id` 갱신) + `seenCount=1`, `firstSeenAt=lastSeenAt=detectedAt` |

**응답 201**
```json
{ "id": 31, "species": "water_deer", "label": "deer_3", "nickname": "뿔 갈라진 고라니", "seenCount": 1 }
```

**초기 `status`는 `UNCONFIRMED`**로 생성합니다(연구자가 나중에 "확정으로 표시"로 올림 — 4.3 참고).

`label`은 서버 자동 채번(3장 참고), 사람이 입력하지 않습니다.

---

### 4.3 `PATCH /api/v1/individuals/{individualId}` — 수정 (부분 수정, 필드 2종 모두 지원 ⚠️)

프론트 호출 2곳 — **같은 엔드포인트를 다른 필드로 호출**합니다:
- [api/individuals.ts:54-68](../react_frontend/src/api/individuals.ts) `updateIndividualNickname()` → `{ "nickname": "..." }`
- [api/individuals.ts:71-85](../react_frontend/src/api/individuals.ts) `setIndividualStatus()` → `{ "status": "CONFIRMED" }` (개체 상세 모달의 "확정으로 표시" 버튼)

즉 요청 바디에 **보낸 필드만 갱신**해야 합니다 (감지 검수 API의 `PATCH .../verification`과 같은 부분수정 패턴).

**요청 예 1**
```json
{ "nickname": "뿔 갈라진 수컷" }
```
**요청 예 2**
```json
{ "status": "CONFIRMED" }
```
`status`로 받을 수 있는 값은 `CONFIRMED` / `UNCONFIRMED` 뿐입니다(`MERGED`는 이 API로 세팅 불가, 4.4 병합으로만 전환).

**응답 200** — 4.1의 item과 동일 구조 (수정 후 전체 값)
```json
{
  "id": 31, "species": "water_deer", "label": "deer_3",
  "nickname": "뿔 갈라진 수컷", "status": "CONFIRMED",
  "seenCount": 17, "firstSeenAt": "2026-06-20T22:10:00Z", "lastSeenAt": "2026-07-22T01:21:44Z"
}
```

`label`은 이 API로 변경 불가.

**에러**: `INDIVIDUAL_NOT_FOUND` 404 (아래 6장 신규 에러코드), `FORBIDDEN_TEAM` 403

---

### 4.4 `POST /api/v1/individuals/{individualId}/merge` — 병합

프론트 호출: [api/individuals.ts:128-142](../react_frontend/src/api/individuals.ts) `mergeIndividual()` — 개체 관리 페이지의 "개체 병합" 모드에서 여러 개체 선택 후, 유지할 개체 하나를 지정하면 나머지를 하나씩 이 API로 호출합니다(반복 호출, 프론트가 3개 이상도 순차 처리).

**요청**
```json
{ "targetIndividualId": 31 }
```
`{individualId}` = 병합되어 없어질 쪽(source), `targetIndividualId` = 남을 쪽.

**서버 동작**
1. `detections.individual_id = {individualId}` 인 행 전부 → `targetIndividualId`로 UPDATE
2. `{individualId}` 개체는 `status = 'MERGED'`, `merged_into_id = targetIndividualId`로 남김 (**삭제하지 않음** — 판단 이력 보존)
3. `targetIndividualId`의 `seenCount`를 옮겨간 건수만큼 증가, `firstSeenAt`/`lastSeenAt`을 옮겨간 감지들의 `detectedAt` 범위로 재계산

**응답 200**
```json
{ "mergedFrom": 44, "mergedInto": 31, "movedDetectionCount": 6 }
```

**에러**: `INDIVIDUAL_NOT_FOUND` 404 (source 또는 target 둘 중 하나라도 없으면), `FORBIDDEN_TEAM` 403 (다른 팀 개체를 대상으로 지정한 경우)

---

## 5. 참고 — `docs/API_SPEC.md` 6장과 다른 점

기존 스펙 문서에 이미 개체 API 초안이 있지만(6.1~6.5), 실제 프론트 구현과 3가지가 다릅니다.
**4장(이 문서)이 실제 계약**이니, 스펙 문서를 고칠 때 참고해주세요.

| 항목 | 기존 API_SPEC.md 6장 | 실제 프론트 구현 (이 문서 4장) |
|---|---|---|
| 목록 응답 형태 | `items`만 있는 **페이지 없는 목록** (0.1의 예외 목록에 `GET /individuals` 포함) | **페이지네이션 있음** (`page`/`size`/`totalElements`/`totalPages`/`hasNext`) — 개체가 많아지면 무한정 쌓이는 목록이라 감지 목록과 같은 패턴이 맞습니다 |
| 목록 응답 필드 | `speciesLabel`, `thumbnailUrl` 포함, `status` 없음 | `status` 포함(상태 필터·확정 배지에 필요), `speciesLabel`/`thumbnailUrl`은 프론트가 안 씀(종 이름은 별도 `GET /species` 마스터로 매핑해서 그림) |
| 목록 쿼리 | `teamId`, `species`만 | `status`, `q`(검색어) 추가 |
| PATCH 대상 | 6.3에 `nickname`만 예시 | `status`도 같은 엔드포인트로 부분수정 (6.4 "감지에 개체 지정"과는 별개 — 그건 이미 구현 안 해도 프론트가 안 씀) |

`6.4 PATCH /detections/{detectionId}/individual`(감지에 개체 지정/해제)는 **현재 프론트가 호출하지 않습니다** — 구현 우선순위에서 빼도 됩니다.

---

## 6. 필요한 에러 코드 추가

`java_backend/src/main/java/com/waildscope/backend/global/exception/ErrorCode.java`에 아래 1개가 없습니다. 기존 패턴(`DETECTION_NOT_FOUND` 등)과 동일하게 추가해주세요.

```java
INDIVIDUAL_NOT_FOUND(HttpStatus.NOT_FOUND, "개체를 찾을 수 없습니다."),
```

---

## 7. 체크리스트

- [ ] `animal_individuals` 테이블에 4장에서 쓰는 컬럼이 전부 있는지 `schema.sql` 확인 (없으면 `ALTER TABLE`)
- [ ] `ErrorCode.INDIVIDUAL_NOT_FOUND` 추가
- [ ] `IndividualController` — `GET`, `POST`, `PATCH /{id}`, `POST /{id}/merge` (4개)
- [ ] `IndividualService` (+ 팀 소속 검증 — 기존 `TeamService.requireMember` 류 재사용)
- [ ] `IndividualMapper.xml` (MyBatis, 이 프로젝트 컨벤션대로 `resultType` + record DTO, `arg-name-based-constructor-auto-mapping`)
- [ ] 라벨 자동 채번 로직 (`species`별 시퀀스, 삭제/병합된 것도 세서 번호 재사용 안 함 — 로봇 UID 채번과 동일 원칙)
- [ ] 프론트 [Individuals.tsx](../react_frontend/src/pages/Individuals.tsx) / [DetectionModal.tsx](../react_frontend/src/components/DetectionModal.tsx)로 실제 동작 확인
