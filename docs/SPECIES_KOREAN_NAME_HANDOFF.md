# 종(species) 한글 이름 등록 API 요청

> **대상**: `java_backend/` 담당자
> **작성 배경**: 탐지 상세(`DetectionModal`)의 "종 정정" 입력창에서 목록에 없는 새 종을
> 등록하면, 한글 이름을 입력할 방법이 없어 **한글 이름 칸(`label_ko`)에 영문 코드가 그대로
> 복사돼 들어갑니다.** 실제로 `chicken`, `kitchen` 같은 테스트성 코드가 이미 이렇게 등록돼
> 종 목록 드롭다운에 한글 없이 영문 그대로 노출되고 있는 것을 확인했습니다.
>
> 프론트는 이미 한글 이름 우선으로 고쳐뒀지만(아래 6장), **`label_ko`에 실제 한글 값을 넣는
> 통로 자체가 백엔드에 없어서** 여기서부터는 백엔드 변경이 필요합니다.

---

## 1. 원인 — `label_ko`에 값을 넣는 경로가 코드값 복사뿐

DB 컬럼 `species.label_ko`는 이미 존재하고 `NOT NULL`입니다. 문제는 **이 컬럼에 값을
써넣는 코드가 딱 한 곳뿐**이고, 거기서 코드값을 그대로 복사해 넣게 하드코딩돼 있다는 점입니다.

- [java_backend/src/main/resources/mapper/SpeciesMapper.xml:79-82](../java_backend/src/main/resources/mapper/SpeciesMapper.xml)
  ```xml
  <insert id="insertIfAbsent">
      INSERT IGNORE INTO species (code, label_ko, display_order)
      VALUES (#{code}, #{code}, #{displayOrder})
  </insert>
  ```
  `label_ko` 자리에 `#{code}`를 그대로 넣습니다. 이 메서드를 호출하는
  [SpeciesService.java:33-45](../java_backend/src/main/java/com/waildscope/backend/domain/species/service/SpeciesService.java) `registerIfAbsent(String code)`도 코드 문자열 하나만 받습니다.

- 이 메서드로 이어지는 요청 DTO에도 애초에 한글 이름을 실을 자리가 없습니다.
  [DetectionVerificationRequest.java:18-25](../java_backend/src/main/java/com/waildscope/backend/domain/detection/dto/DetectionVerificationRequest.java)
  ```java
  public record DetectionVerificationRequest(
          @NotNull VerificationStatus status,
          /** 자유 입력. 마스터에 없어도 되고, 없으면 자동 등록된다 (8.1) */
          String species
  ) { ... }
  ```
  필드가 `species`(영문 코드) 하나뿐이라, 프론트가 한글을 같이 보내도 받을 필드가 없어 버려집니다.

- 종 코드 자체는 정책상 영문만 허용합니다(의도된 설계입니다 — 아래 5장 참고).
  [SpeciesCode.java:20-21](../java_backend/src/main/java/com/waildscope/backend/domain/species/vo/SpeciesCode.java)
  > "한글은 거부한다. 이 값은 표시명이 아니라 차트 색상과 마스터 조인의 키이고,
  > 계약상 영문 스네이크다. 국명은 `species.label_ko`가 갖는다."

즉 **"영문 코드는 키, 한글 이름은 `label_ko`"라는 설계 의도는 이미 있는데, 그 한글 이름을
실제로 채워 넣는 API가 아직 구현되지 않은 상태**입니다.

---

## 2. 필요한 변경 — 종 등록 API에 `nameKo` 추가

### 2.1 새 엔드포인트 제안: `POST /api/v1/species`

지금 `SpeciesController`([java_backend/src/main/java/com/waildscope/backend/domain/species/controller/SpeciesController.java](../java_backend/src/main/java/com/waildscope/backend/domain/species/controller/SpeciesController.java))에는
조회용 `GET`만 있습니다. 여기에 등록용 `POST`를 추가해주세요.

**요청**
```json
{
  "code": "raccoon_dog",     // 필수, SpeciesCode.normalize() 그대로 재사용
  "nameKo": "너구리"          // 필수, 공백 불가
}
```

**응답 201** — `SpeciesResponse` (기존 `GET`과 동일한 형태) 그대로 반환.

**에러**
- `code`가 이미 마스터에 있으면 `409 DUPLICATE_SPECIES_CODE` (기존 `insertIfAbsent`는 `INSERT IGNORE`라 충돌을 그냥 삼키는데, 이 엔드포인트는 사용자가 명시적으로 "새로 만들겠다"고 요청한 거라 이미 있으면 에러로 알려주는 게 맞습니다)
- `nameKo` 공백/누락이면 `400 INVALID_INPUT`

### 2.2 매퍼에 `insertWithLabel` 추가

`insertIfAbsent`(label_ko=code 고정)는 검수 자동 등록 경로가 계속 써야 하므로 **그대로 두고**,
별도 메서드를 추가하는 걸 권장합니다.

```xml
<insert id="insertWithLabel">
    INSERT INTO species (code, label_ko, display_order)
    VALUES (#{code}, #{nameKo}, #{displayOrder})
</insert>
```

`code`가 PK라 이미 있으면 `DuplicateKeyException`이 던져집니다 — `GlobalExceptionHandler`에서
`DUPLICATE_SPECIES_CODE` 409로 매핑하거나, 서비스 단에서 `existsByCode()` 선체크로 처리하시면 됩니다
(로봇 `device_id` 중복 처리와 같은 패턴, `CLAUDE.md` 3장 참고).

### 2.3 권한

`GET /species`처럼 팀 소속 여부와 무관하게 로그인 유저 전체 허용으로 충분해 보입니다
(종 마스터는 팀 전용 리소스가 아님). 다만 지금 검수 정정 자동 등록 경로에 role 제한이
전혀 없는 것과 형평성을 고려하면, 오남용 방지 차원에서 MANAGER 이상으로 제한할지는
팀 논의가 필요할 것 같습니다.

---

## 3. 기존 오염 데이터 정리 필요

`chicken`, `kitchen`처럼 이미 `label_ko = code`로 등록된 행이 있습니다. 위 API가 생기면
관리자가 직접 고칠 방법이 없으니(수정 API는 이번 범위에 없음), 다음 중 하나가 필요합니다.

- 가장 간단한 방법: 운영 DB에서 직접 `UPDATE species SET label_ko = '<한글명>' WHERE code = '...'`
  (또는 테스트성 데이터면 `DELETE`) — 코드 변경 없이 데이터로 해결.
- 또는 `PUT /api/v1/species/{code}` 수정 API까지 같이 만들면 재발 시에도 UI에서 바로 고칠 수 있습니다(선택 사항, 이번 요청의 필수 범위는 아님).

---

## 4. 프론트에서 이미 해둔 것 / 앞으로 붙일 것

- [react_frontend/src/components/DetectionModal.tsx:313-345](../react_frontend/src/components/DetectionModal.tsx) — 종 정정 입력창을 한글 이름 우선으로 고쳐뒀습니다(목록 선택 시 한글이 입력창에 채워지고, 제출 시 한글/영문 어느 쪽이든 기존 종 목록과 대조해 올바른 영문 코드로 변환).
- 위 §2 API가 생기면, 이 입력창 드롭다운 맨 아래에 "종 추가" 버튼을 붙여서 `code` + `nameKo`를 입력받아 `POST /api/v1/species`를 호출하고, 응답으로 받은 종을 바로 목록에 반영하는 UI를 이어서 구현할 예정입니다. (프론트 쪽 이 작업은 API 완성 후 진행합니다.)

---

## 5. 참고 — 왜 코드는 영문, 이름은 한글로 분리했는지

`SpeciesCode.java`(§1)에 이미 이유가 적혀 있습니다: `species` 코드는 차트 색상 팔레트
인덱스(`display_order`)와 마스터 조인 키로 쓰이기 때문에 표기 흔들림(`"Water Deer"` vs
`"water-deer"`)이 생기면 같은 종이 도넛 차트에서 여러 조각으로 갈라집니다. 그래서 코드는
계속 영문 스네이크케이스로 강제하고, 한글은 `label_ko`라는 별도 표시용 컬럼에 두는 지금
설계 방향은 유지하는 게 맞다고 봅니다 — 이번 요청은 그 `label_ko`를 채우는 통로 하나만
추가해달라는 것입니다.
