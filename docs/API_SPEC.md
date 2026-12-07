# waildscope API 명세 (v0.3)

> **대상**: React 웹 프론트 ↔ Spring 백엔드
> 스키마: `schema.sql` (10 테이블) · 화면: `screens.html` · 흐름: `USER_FLOW.md`
> 인증 설계 근거: `ERD_AUTH.md` · 미결 사항·할 일: `TODO.md`
> MQTT·영상 규약은 아직 문서가 없다 (`TODO.md` B-2, B-6). 이 문서는 앱↔서버만 다룬다.

| 항목 | 값 |
|---|---|
| Base URL | `https://{host}/api/v1` |
| 인증 | `Authorization: Bearer {accessToken}` |
| Content-Type | `application/json; charset=utf-8` |
| 시각 | UTC, ISO-8601 (`2026-07-22T09:15:30Z`) |
| 좌표 | WGS84, 소수점 7자리 |

---

## 0. 공통 규약

### 0.1 응답 포맷

모든 응답은 이 형태로 감싼다. 성공/실패 판단은 HTTP 상태 코드가 아니라 `success`로 한다.

**성공**
```json
{
  "success": true,
  "data": { },
  "error": null
}
```

**실패**
```json
{
  "success": false,
  "data": null,
  "error": {
    "code": "FORBIDDEN_ROBOT",
    "message": "소속 팀의 로봇이 아닙니다"
  }
}
```

**목록** — 두 가지가 있다. 섞지 말 것.

*페이징 있는 목록* — 감지처럼 무한히 쌓이는 것
```json
{
  "success": true,
  "data": {
    "items": [ ],
    "page": 0,
    "size": 20,
    "totalElements": 143,
    "totalPages": 8,
    "hasNext": true
  },
  "error": null
}
```
해당 API: `GET /detections`

*페이징 없는 목록* — 개수가 뻔한 것 (`items`만 준다)
```json
{
  "success": true,
  "data": { "items": [ ] },
  "error": null
}
```
해당 API: `GET /teams`, `GET /invitations`, `GET /teams/{id}/members`,
`GET /teams/{id}/invitations`, `GET /robots`, `GET /detections/map`, `GET /individuals`

> 아래 각 API의 "응답" 예시는 **`data` 안쪽만** 표기한다. 실제로는 위 봉투에 감싸인다.

### 0.2 에러 코드

| code | HTTP | 설명 |
|---|---|---|
| `INVALID_INPUT` | 400 | 요청 값 검증 실패 |
| `UNAUTHORIZED` | 401 | 토큰 없음/만료/위조 |
| `INVALID_ID_TOKEN` | 401 | 구글 ID Token 검증 실패 |
| `FORBIDDEN_TEAM` | 403 | 소속 팀이 아님 |
| `FORBIDDEN_ROBOT` | 403 | 소속 팀의 로봇이 아님 |
| `REQUIRE_OWNER` | 403 | OWNER 권한 필요 (권한 변경 등) |
| `REQUIRE_MANAGER` | 403 | MANAGER 이상 권한 필요 (초대·팀 수정 등) |
| `TEAM_NOT_FOUND` | 404 | |
| `ROBOT_NOT_FOUND` | 404 | |
| `DETECTION_NOT_FOUND` | 404 | |
| `INVITATION_NOT_FOUND` | 404 | |
| `DUPLICATE_INVITATION` | 409 | 이미 초대된 이메일 |
| `ALREADY_MEMBER` | 409 | 이미 팀원 |
| `LAST_OWNER` | 409 | 마지막 OWNER는 탈퇴 불가 |
| `ROBOT_OFFLINE` | 409 | 로봇 오프라인 |
| `CONTROL_OCCUPIED` | 409 | 다른 사용자가 조종 중 |
| `INVITATION_EXPIRED` | 410 | 초대 만료 |
| `SESSION_TIMEOUT` | 410 | 조종 세션 만료 |
| `INTERNAL_ERROR` | 500 | |

`message`는 한국어 사용자 노출 문구다. 앱은 `code`로 분기하고 `message`를 그대로 보여주면 된다.

### 0.2b 시각 표기 ★

**모든 시각은 UTC ISO-8601, 초 단위, 끝에 `Z` 를 붙인다.**

```
2026-07-22T01:21:44Z      ← 이 형식만 쓴다
2026-07-22T01:21:44       ← 금지 (어느 나라 기준인지 알 수 없다)
2026-07-22T10:21:44+09:00 ← 금지 (오프셋 표기를 섞지 않는다)
```

- 요청·응답·DB·MQTT 페이로드가 **전부 UTC**다. 변환 지점을 만들지 않는 것이 규약의 목적이다.
- 밀리초는 쓰지 않는다. DB `DATETIME` 이 초 단위다.
- 한국시간 표시는 **클라이언트가 한다.** 서버는 KST 를 만들지 않는다.
- ⚠️ `DATETIME` 은 타임존을 저장하지 않는다. "이 컬럼은 항상 UTC" 라는 규약을 코드가 지켜야 한다.
- 로봇/AI 가 보내는 `detectedAt` 도 이 형식이다 (`TODO.md` B-1 에서 확정).

### 0.3 권한 규칙

팀 내 롤은 **OWNER / MANAGER / MEMBER** 3단계다.

> **OWNER 는 팀당 정확히 1명이다.** DB 유니크 제약(`uk_team_owner`)으로 강제된다.
> MANAGER·MEMBER 는 여러 명일 수 있다.

| 작업 | OWNER | MANAGER | MEMBER |
|---|---|---|---|
| 팀/로봇/감지 조회, 로봇 조종, 개체 라벨 수정 | ✅ | ✅ | ✅ |
| 팀 정보 수정 | ✅ | ✅ | ❌ |
| 팀원 초대·초대 조회·취소 | ✅ | ✅ | ❌ |
| 로봇 등록·삭제 | ✅ | ✅ | ❌ |
| 팀원 제거 | 전부 | **MEMBER 만** | ❌ |
| 팀원 권한 변경 (= 소유권 양도) | ✅ | ❌ | ❌ |
| 팀 나가기 | 양도 후에만 | ✅ | ✅ |

**권한 변경을 OWNER 전용으로 두는 이유**: MANAGER 에게 열면 스스로 OWNER 가 될 수 있어
1인 소유 원칙이 무너진다. 같은 이유로 MANAGER 끼리는 서로 제거할 수 없다(관리자 축출 방지).

모든 로봇 관련 요청은 아래 검증을 통과해야 한다.

```sql
SELECT EXISTS (
  SELECT 1 FROM robots r
  JOIN team_members tm ON tm.team_id = r.team_id
  WHERE r.robot_uid = #{robotUid} AND tm.user_id = #{userId}
    AND r.deleted_at IS NULL
);
```

### 0.4 토큰 정책 ★

| 토큰 | 전달 방식 | 수명 | 용도 |
|---|---|---|---|
| **Access Token** | 응답 body `data.accessToken` | 30분 | 이후 모든 요청. `Authorization: Bearer {token}` |
| **Refresh Token** | **httpOnly 쿠키** (`refreshToken`) | 14일 | Access Token 재발급. **body에 담지 않는다** |

**Refresh Token은 body로 주고받지 않는다.** 클라이언트는 값 자체를 볼 수 없다.

쿠키 속성:

| 속성 | 값 | 이유 |
|---|---|---|
| `HttpOnly` | O | JS에서 접근 불가 |
| `Path` | `/api/v1/auth` | 재발급·로그아웃 요청에만 실려 간다 |
| `SameSite` | `Lax` (로컬) / `None` (배포) | 도메인이 다르면 `None` 필수 |
| `Secure` | `false` (로컬) / `true` (배포) | `SameSite=None`이면 강제 |
| `Max-Age` | 14일 | |

- 클라이언트는 요청에 **`credentials: 'include'`** (axios는 `withCredentials: true`)를 붙여야 한다.
- 재발급 시 기존 Refresh Token은 즉시 무효화되고 새 토큰이 내려온다(**rotation**).
- Access Token이 만료되면 **401 `UNAUTHORIZED`** 가 온다. 클라이언트는 그때
  `POST /auth/reissue` 를 한 번 호출하고 원래 요청을 재시도한다.
  (만료 시각을 미리 알려주는 `expiresIn` 필드는 두지 않는다. 401 기반이 더 단순하고 정확하다.)

**클라이언트는 React 웹이다.** 그래서 이 구조가 성립한다 — httpOnly 쿠키의 이점(XSS로
토큰 탈취 불가)은 브라우저에서만 유효하다.

프론트가 지켜야 할 것:
- 모든 요청에 `withCredentials: true`. **없으면 재발급이 조용히 죽는다**
- Access Token은 **메모리 보관**. `localStorage`에 넣으면 쿠키를 httpOnly로 만든 의미가 없다
- 401 → `POST /auth/reissue` 1회 → 원요청 재시도 하는 인터셉터를 둔다

> ⚠️ **배포 시**: 프론트/백엔드 도메인이 다르면 `SameSite=None` + `Secure=true`가 강제된다.
> 즉 **HTTPS가 없으면 로그인이 안 된다.** CORS도 `allowCredentials=true`가 필요하고,
> 이때 오리진 와일드카드(`*`)는 쓸 수 없다. → `TODO.md` **A-4**

---

## 1. 인증 (구현완료 — `TODO.md` A-1/A-2 반영 필요)

### 1.1 구글 로그인 / 자동 회원가입

```
POST /auth/google
```

회원가입 API는 따로 없다. 없으면 만들고 있으면 로그인한다 (Just-In-Time provisioning).

**요청**
```json
{ "idToken": "eyJhbGciOiJSUzI1NiIsImtpZCI6..." }
```

**응답 200**
```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "user": {
    "id": 1,
    "email": "yeon@univ.ac.kr",
    "name": "김연구",
    "profileImage": "https://lh3.googleusercontent.com/a/ACg8oc...",
    "role": "USER"
  }
}
```

응답 헤더에 Refresh Token 쿠키가 함께 내려온다.
```
Set-Cookie: refreshToken=8f14e45f...; HttpOnly; Path=/api/v1/auth; SameSite=Lax; Max-Age=1209600
```

**신규 가입인지는 응답으로 알려주지 않는다.** 로그인 직후 `GET /teams`를 호출해서
소속 팀이 없으면 온보딩으로 보낸다(2.1). 분기 기준을 하나로 유지하기 위해서다 —
`isNewUser`를 쓰면 "가입은 예전에 했지만 아직 팀이 없는 사람"이 새어 나간다.

**에러**: `INVALID_ID_TOKEN` 401

---

### 1.2 토큰 재발급

```
POST /auth/reissue
```

**요청 본문 없음.** Refresh Token은 쿠키로 자동 전송된다.
```
Cookie: refreshToken=8f14e45f...      ← 브라우저가 자동 첨부 (credentials 필요)
```

**응답 200** — 1.1과 동일 구조 (`accessToken` + `user`)
```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "user": { "id": 1, "email": "yeon@univ.ac.kr", "name": "김연구", "profileImage": "...", "role": "USER" }
}
```

새 Refresh Token 쿠키가 다시 내려온다(rotation). 기존 토큰은 즉시 `revoked` 처리한다.

**에러**: `UNAUTHORIZED` 401 — 쿠키가 없거나 만료·무효화된 토큰.
이 경우 클라이언트는 로그인 화면으로 보낸다.

---

### 1.3 로그아웃

```
POST /auth/logout
```

**요청 본문 없음.** 쿠키의 Refresh Token을 무효화한다.

**응답 200** — `data: null`

응답 헤더로 쿠키를 삭제한다.
```
Set-Cookie: refreshToken=; Path=/api/v1/auth; Max-Age=0
```

클라이언트는 저장 중이던 Access Token도 함께 폐기한다.

---

### 1.4 내 정보

```
GET /users/me
```

**응답 200**
```json
{
  "id": 1,
  "email": "yeon@univ.ac.kr",
  "name": "김연구",
  "profileImage": "https://lh3.googleusercontent.com/a/ACg8oc...",
  "role": "USER",
  "status": "ACTIVE",
  "createdAt": "2026-06-01T02:11:00Z"
}
```

---

## 2. 온보딩 / 초대

### 2.1 내 팀 목록 ★분기 기준

```
GET /teams
```

**로그인 직후 반드시 호출한다.** 이 응답으로 어느 화면으로 갈지 정한다.

**응답 200**
```json
{
  "items": [
    {
      "id": 1,
      "name": "산악생태연구팀",
      "description": "지리산 일대 포유류 개체군 조사",
      "myRole": "OWNER",
      "memberCount": 4,
      "robotCount": 3,
      "joinedAt": "2026-06-01T02:15:00Z"
    }
  ]
}
```

**빈 배열일 때**
```json
{ "items": [] }
```

**앱 분기**

| 조건 | 이동 |
|---|---|
| `items.length > 0` | 대시보드 (05) |
| `items.length == 0` + 초대 있음 | 초대 목록 (03) |
| `items.length == 0` + 초대 없음 | 대기 (02) |

초대 여부는 2.2를 함께 호출해서 판단한다. 두 요청을 병렬로 보내면 된다.

---

### 2.2 내가 받은 초대

```
GET /invitations
```

로그인한 사용자의 **이메일과 일치하는** PENDING 초대를 반환한다.

**응답 200**
```json
{
  "items": [
    {
      "id": 7,
      "teamId": 1,
      "teamName": "산악생태연구팀",
      "inviterName": "이박사",
      "role": "MEMBER",
      "createdAt": "2026-07-20T05:30:00Z",
      "expiresAt": "2026-07-27T05:30:00Z"
    },
    {
      "id": 9,
      "teamId": 4,
      "teamName": "조류행동관찰팀",
      "inviterName": "최연구",
      "role": "MEMBER",
      "createdAt": "2026-07-17T11:02:00Z",
      "expiresAt": "2026-07-24T11:02:00Z"
    }
  ]
}
```

만료됐거나 이미 응답한 초대는 포함하지 않는다.

---

### 2.3 초대 수락

```
POST /invitations/{invitationId}/accept
```

**요청 본문 없음**

**응답 200**
```json
{
  "teamId": 1,
  "teamName": "산악생태연구팀",
  "role": "MEMBER"
}
```

`team_members` INSERT와 `team_invitations.status = 'ACCEPTED'` 갱신을 **한 트랜잭션**으로 처리한다.

수락 후 앱은 해당 팀 대시보드로 이동한다.

**서버는 초대 대상이 본인인지 확인한다.** 로그인한 사용자의 이메일과 초대의 이메일이 다르면
`invitationId`만 바꿔가며 남의 초대를 가로챌 수 있기 때문이다.
남의 초대인지 이미 처리된 초대인지 알려주는 것 자체가 정보 노출이므로 **둘 다 `INVITATION_NOT_FOUND` 404**로 답한다.
(2.4 거절도 같다.)

**에러**: `INVITATION_NOT_FOUND` 404, `INVITATION_EXPIRED` 410, `ALREADY_MEMBER` 409

---

### 2.4 초대 거절

```
POST /invitations/{invitationId}/decline
```

**응답 200** — `data: null`

`status = 'DECLINED'`로만 바꾼다. 행은 지우지 않는다(이력 보존).

---

## 3. 팀

### 3.1 팀 생성

```
POST /teams
```

**요청**
```json
{
  "name": "산악생태연구팀",
  "description": "지리산 일대 포유류 개체군 조사"
}
```

| 필드 | 타입 | 필수 | 제약 |
|---|---|---|---|
| `name` | string | O | 1~100자 |
| `description` | string | X | 최대 500자 |

**응답 201**
```json
{
  "id": 1,
  "name": "산악생태연구팀",
  "description": "지리산 일대 포유류 개체군 조사",
  "myRole": "OWNER",
  "memberCount": 1,
  "robotCount": 0,
  "createdAt": "2026-07-22T01:20:00Z"
}
```

생성자는 자동으로 OWNER가 된다 (`teams.created_by` + `team_members.role = 'OWNER'`).

---

### 3.2 팀 상세

```
GET /teams/{teamId}
```

**응답 200**
```json
{
  "id": 1,
  "name": "산악생태연구팀",
  "description": "지리산 일대 포유류 개체군 조사",
  "myRole": "OWNER",
  "memberCount": 4,
  "robotCount": 3,
  "createdAt": "2026-06-01T02:15:00Z"
}
```

**`myRole`은 UI 분기용이다.** 앱은 이 값으로 초대·등록 버튼 노출 여부를 정한다.

---

### 3.3 팀 수정 (OWNER · MANAGER)

```
PATCH /teams/{teamId}
```

**요청** — 변경할 필드만 보낸다
```json
{ "description": "지리산·덕유산 일대 포유류 조사" }
```

**응답 200** — 3.2와 동일 구조

**에러**: `REQUIRE_MANAGER` 403

---

### 3.4 팀원 목록

```
GET /teams/{teamId}/members
```

**응답 200**
```json
{
  "items": [
    {
      "userId": 1,
      "name": "김연구",
      "email": "yeon@univ.ac.kr",
      "profileImage": "https://lh3.googleusercontent.com/a/ACg8oc...",
      "role": "OWNER",
      "joinedAt": "2026-06-01T02:15:00Z",
      "isMe": true
    },
    {
      "userId": 2,
      "name": "이박사",
      "email": "lee@univ.ac.kr",
      "profileImage": null,
      "role": "MEMBER",
      "joinedAt": "2026-06-03T07:40:00Z",
      "isMe": false
    }
  ]
}
```

---

### 3.5 대기 중인 초대 목록 (OWNER · MANAGER)

```
GET /teams/{teamId}/invitations
```

팀 관리 화면에서 "초대 대기" 배지로 보여줄 목록.

**응답 200**
```json
{
  "items": [
    {
      "id": 12,
      "email": "choi@univ.ac.kr",
      "role": "MEMBER",
      "inviterName": "김연구",
      "createdAt": "2026-07-19T03:00:00Z",
      "expiresAt": "2026-07-26T03:00:00Z"
    }
  ]
}
```

---

### 3.6 팀원 초대 (OWNER · MANAGER)

```
POST /teams/{teamId}/invitations
```

**요청**
```json
{
  "email": "choi@univ.ac.kr",
  "role": "MEMBER"
}
```

가입 여부와 무관하게 이메일로 초대한다. 미가입자는 가입 후 2.2에서 초대를 보게 된다.

**응답 201**
```json
{
  "id": 12,
  "email": "choi@univ.ac.kr",
  "role": "MEMBER",
  "expiresAt": "2026-07-29T01:25:00Z"
}
```

만료 기본값 7일.

`role` 에는 `MANAGER` 또는 `MEMBER` 를 넣는다. **`OWNER` 로는 초대할 수 없다** —
소유권은 초대가 아니라 양도(3.8)로만 넘어간다.

**에러**: `DUPLICATE_INVITATION` 409, `ALREADY_MEMBER` 409, `REQUIRE_MANAGER` 403

---

### 3.7 초대 취소 (OWNER · MANAGER)

```
DELETE /invitations/{invitationId}
```

**응답 200** — `data: null`

`status = 'CANCELED'`로 바꾼다.

---

### 3.8 팀원 권한 변경 (OWNER 전용) ★ 소유권 양도

```
PATCH /teams/{teamId}/members/{userId}
```

**요청**
```json
{ "role": "MANAGER" }
```

**응답 200**
```json
{ "userId": 2, "role": "MANAGER" }
```

**`role: "OWNER"` 는 곧 소유권 양도다.** OWNER 가 팀당 1명이므로,
대상을 OWNER 로 올리면 **요청자(기존 OWNER)는 자동으로 MANAGER 로 내려간다.**

```
PATCH /teams/1/members/2  { "role": "OWNER" }

  before                  after
  user1: OWNER    →       user1: MANAGER   ← 자동 강등
  user2: MEMBER   →       user2: OWNER
```

되돌리려면 새 OWNER 가 다시 넘겨줘야 한다. **UI 에서 확인 절차를 두는 걸 권한다.**

**에러**
- `REQUIRE_OWNER` 403 — MANAGER 는 권한을 바꿀 수 없다 (열면 스스로 OWNER 가 될 수 있다)
- `LAST_OWNER` 409 — OWNER 가 자신을 MANAGER/MEMBER 로 낮추려 할 때. 받을 사람을 먼저 지정해야 한다
- `TEAM_NOT_FOUND` 404 — 대상이 이 팀의 팀원이 아님

---

### 3.9 팀원 제거 (OWNER · MANAGER)

```
DELETE /teams/{teamId}/members/{userId}
```

**응답 200** — `data: null`

**MANAGER 는 MEMBER 만 내보낼 수 있다.** 동료 MANAGER 를 서로 제거할 수 있으면
관리자끼리 축출이 가능해지기 때문이다. OWNER 는 MANAGER·MEMBER 를 모두 내보낼 수 있다.

**에러**
- `REQUIRE_MANAGER` 403 — MEMBER 가 호출
- `REQUIRE_OWNER` 403 — MANAGER 가 다른 MANAGER 를 제거하려 할 때
- `LAST_OWNER` 409 — OWNER 는 제거할 수 없다. 소유권을 먼저 넘겨야 한다
- `TEAM_NOT_FOUND` 404 — 대상이 이 팀의 팀원이 아님

---

### 3.10 팀 나가기

```
DELETE /teams/{teamId}/members/me
```

**응답 200** — `data: null`

**에러**: `LAST_OWNER` 409 — **OWNER 는 나갈 수 없다.** OWNER 가 팀당 1명이므로,
3.8 로 다른 팀원에게 소유권을 넘긴 뒤에야 나갈 수 있다. MANAGER·MEMBER 는 제약 없이 나간다.

---

## 4. 로봇

### 4.1 로봇 목록 ★대시보드 핵심

```
GET /robots?teamId=1
```

| 쿼리 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `teamId` | long | O | 조회할 팀 |

**응답 200**
```json
{
  "items": [
    {
      "id": 1,
      "robotUid": "robot-001",
      "name": "1번 산악로봇",
      "status": "ONLINE",
      "batteryLevel": 78,
      "lat": 37.5665123,
      "lng": 126.9779456,
      "lastSeenAt": "2026-07-22T01:24:50Z",
      "occupiedBy": null,
      "occupiedByMe": false
    },
    {
      "id": 2,
      "robotUid": "robot-002",
      "name": "2번 계곡로봇",
      "status": "ONLINE",
      "batteryLevel": 41,
      "lat": 37.5701200,
      "lng": 126.9812300,
      "lastSeenAt": "2026-07-22T01:24:10Z",
      "occupiedBy": "이박사",
      "occupiedByMe": false
    },
    {
      "id": 3,
      "robotUid": "robot-003",
      "name": "3번 능선로봇",
      "status": "OFFLINE",
      "batteryLevel": null,
      "lat": 37.5588000,
      "lng": 126.9701000,
      "lastSeenAt": "2026-07-21T23:12:00Z",
      "occupiedBy": null,
      "occupiedByMe": false
    }
  ]
}
```

**`occupiedBy`가 UI 분기의 핵심이다.** `control_sessions`에서 ACTIVE 세션을 조인해 채운다.

| 상태 | 앱 표시 |
|---|---|
| `ONLINE` + `occupiedBy == null` | 초록 점 + `조종` 버튼 |
| `ONLINE` + `occupiedBy != null` | 초록 점 + `{occupiedBy} 조종 중` 배지 |
| `ONLINE` + `occupiedByMe == true` | 초록 점 + `조종 계속` 버튼 |
| `CHARGING` | 노랑 점 + `충전 중` (조종 버튼 숨김) |
| `OFFLINE` | 회색 점 + `오프라인` |
| `ERROR` | 빨강 점 + `점검 필요` |

`occupiedByMe`는 앱을 껐다 켰을 때 자기 세션으로 복귀시키기 위해 필요하다.

---

### 4.2 로봇 상세

```
GET /robots/{robotUid}
```

**응답 200**
```json
{
  "id": 1,
  "robotUid": "robot-001",
  "name": "1번 산악로봇",
  "teamId": 1,
  "teamName": "산악생태연구팀",
  "status": "ONLINE",
  "batteryLevel": 78,
  "lat": 37.5665123,
  "lng": 126.9779456,
  "heading": 271.30,
  "lastSeenAt": "2026-07-22T01:24:50Z",
  "occupiedBy": null,
  "occupiedByMe": false,
  "todayDetectionCount": 23,
  "createdAt": "2026-06-05T04:00:00Z"
}
```

**에러**: `ROBOT_NOT_FOUND` 404, `FORBIDDEN_ROBOT` 403

---

### 4.3 로봇 등록 (OWNER)

```
POST /robots
```

**요청**
```json
{
  "teamId": 1,
  "name": "4번 계곡로봇"
}
```

`robotUid`는 **서버가 자동 생성한다.** 사람이 입력하면 중복·오타로 MQTT 토픽이 충돌한다.

**응답 201**
```json
{
  "id": 4,
  "robotUid": "robot-004",
  "name": "4번 계곡로봇",
  "status": "OFFLINE",
  "mqttUsername": "robot-004",
  "mqttPassword": "kQ7xR2mN9pL4vT8w",
  "mqttBrokerUrl": "mqtts://mqtt.waildscope.io:8883"
}
```

**`mqttPassword`는 이 응답에서 한 번만 반환된다.** 이후 조회 API에서는 절대 내려주지 않는다. 앱은 이 값을 화면에 표시하고, 사용자가 펌웨어에 입력하도록 안내한다.

**에러**: `REQUIRE_OWNER` 403

---

### 4.4 로봇 수정 (OWNER)

```
PATCH /robots/{robotUid}
```

**요청**
```json
{ "name": "4번 능선로봇" }
```

`robotUid`는 변경할 수 없다.

**응답 200** — 4.2와 동일 구조

---

### 4.5 로봇 삭제 (OWNER)

```
DELETE /robots/{robotUid}
```

소프트 삭제(`deleted_at`). 기존 감지 데이터는 남는다.

**응답 200** — `data: null`

**에러**: `CONTROL_OCCUPIED` 409 — 조종 중인 로봇은 삭제할 수 없다

---

### 4.6 영상 스트림 토큰

```
GET /robots/{robotUid}/stream-token
```

**응답 200**
```json
{
  "streamUrl": "wss://stream.waildscope.io/robot-001",
  "token": "eyJhbGciOiJIUzI1NiJ9.eyJyb2JvdFVpZCI6...",
  "expiresIn": 60
}
```

TTL 60초. 앱은 이 토큰으로 영상 채널에 접속한다. 만료 전에 재발급받아야 한다.

**에러**: `ROBOT_OFFLINE` 409

---

## 5. 감지

### 5.0 감지 수신 (내부) 🔴 **AI팀 합의 대기 — 자리만 잡아둔 것**

> **이 API가 없으면 `detections` 테이블은 영원히 비어 있고, 아래 조회 API는 전부 빈 배열을 준다.**
> 전송 방식·페이로드·이미지 처리 주체가 모두 미정이다. → `TODO.md` **B-1**
> **아래 내용은 초안이며 합의 전까지 구현하지 않는다.**

```
POST /internal/detections
```

일반 유저 JWT가 아니라 **내부 전용 인증**을 쓴다(고정 API Key 등, 방식 미정).

**데이터 흐름**
```
[젯슨나노 YOLO] → [코어AI 가공] → POST /internal/detections → [detections 테이블]
```

**요청 (초안)**
```json
{
  "robotUid": "robot-001",
  "species": "water_deer",
  "confidence": 0.9234,
  "lat": 37.5665123,
  "lng": 126.9779456,
  "altitude": 145.20,
  "gpsAccuracy": 8.50,
  "heading": 271.30,
  "imageUrl": "s3://waildscope/det/2026/07/22/abc123.jpg",
  "imageWidth": 1920,
  "imageHeight": 1080,
  "detectedAt": "2026-07-22T01:21:44Z"
}
```

**서버 동작 (초안)**
1. `robotUid` → `robots.id` 조회 (없는 uid면 404 `ROBOT_NOT_FOUND`)
2. `detections` INSERT — `location`을 `ST_SRID(POINT(lng, lat), 4326)`로 **함께** 채운다
3. 해당 로봇을 조종 중인 세션이 있으면 WebSocket으로 `DETECTION` 푸시 (7.2)

**합의 전에 정할 것 5가지**

| # | 항목 | 선택지 |
|---|---|---|
| 1 | 전송 방식 | REST POST  vs MQTT `robot/{uid}/detection` 구독 |
| 2 | 페이로드 스키마 | 필드명·필수여부·좌표 유무 |
| 3 | **S3 업로드 주체** ★ | AI팀이 올리고 URL만 전달 **(권장)** vs 백엔드가 이미지를 받아 올림 |
| 4 | 내부 인증 | 고정 API Key **(권장)** vs mTLS |
| 5 | 실패 처리 | AI팀이 재시도하는가, 백엔드가 큐에 쌓는가 |

> 3번이 핵심이다. **백엔드가 올리는 쪽이면 S3 SDK·버킷·IAM 작업이 통째로 추가된다.**

---

### 5.1 감지 목록

```
GET /detections?teamId=1&page=0&size=20
```

| 쿼리 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `teamId` | long | O | |
| `robotUid` | string | X | 특정 로봇만 |
| `species` | string | X | 종 필터 |
| `individualId` | long | X | 특정 개체만 |
| `unassigned` | boolean | X | `true`면 개체 미지정만 |
| `from` / `to` | ISO-8601 | X | 기간 |
| `page` / `size` | int | X | 기본 0 / 20 |

**응답 200**
```json
{
  "items": [
    {
      "id": 4821,
      "robotUid": "robot-001",
      "robotName": "1번 산악로봇",
      "species": "water_deer",
      "speciesLabel": "고라니",
      "confidence": 0.9234,
      "lat": 37.5665123,
      "lng": 126.9779456,
      "imageUrl": "https://cdn.waildscope.io/det/2026/07/22/abc123.jpg",
      "thumbnailUrl": "https://cdn.waildscope.io/det/2026/07/22/abc123_thumb.jpg",
      "individualId": 31,
      "individualLabel": "deer_3",
      "detectedAt": "2026-07-22T01:21:44Z"
    },
    {
      "id": 4820,
      "robotUid": "robot-002",
      "robotName": "2번 계곡로봇",
      "species": "wild_boar",
      "speciesLabel": "멧돼지",
      "confidence": 0.8817,
      "lat": 37.5701200,
      "lng": 126.9812300,
      "imageUrl": "https://cdn.waildscope.io/det/2026/07/22/def456.jpg",
      "thumbnailUrl": "https://cdn.waildscope.io/det/2026/07/22/def456_thumb.jpg",
      "individualId": null,
      "individualLabel": null,
      "detectedAt": "2026-07-22T01:12:03Z"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 143,
  "totalPages": 8,
  "hasNext": true
}
```

`species`는 저장값(영문 스네이크), `speciesLabel`은 표시용 한글이다. 매핑은 서버가 한다.

> 🔴 `species` 어휘(영문 스네이크 목록)는 AI 팀과 합의 대기 중이다. → `TODO.md` **B-8**

---

### 5.2 감지 상세

```
GET /detections/{detectionId}
```

**응답 200**
```json
{
  "id": 4821,
  "robotUid": "robot-001",
  "robotName": "1번 산악로봇",
  "species": "water_deer",
  "speciesLabel": "고라니",
  "confidence": 0.9234,
  "lat": 37.5665123,
  "lng": 126.9779456,
  "altitude": 145.20,
  "gpsAccuracy": 8.50,
  "heading": 271.30,
  "imageUrl": "https://cdn.waildscope.io/det/2026/07/22/abc123.jpg",
  "imageWidth": 1920,
  "imageHeight": 1080,
  "individual": {
    "id": 31,
    "label": "deer_3",
    "nickname": "뿔 갈라진 고라니"
  },
  "detectedAt": "2026-07-22T01:21:44Z",
  "createdAt": "2026-07-22T01:21:46Z"
}
```

개체 미지정이면 `"individual": null`.

---

### 5.3 지도 조회 (bbox)

```
GET /detections/map?teamId=1&minLat=37.55&maxLat=37.58&minLng=126.96&maxLng=127.00
```

지도 화면 전용. 공간 인덱스를 타는 `MBRContains`를 쓴다.

| 쿼리 | 필수 | 설명 |
|---|---|---|
| `teamId` | O | |
| `minLat` / `maxLat` / `minLng` / `maxLng` | O | 화면 경계 |
| `from` / `to` | X | 기간 |
| `species` | X | |
| `limit` | X | 기본 500, 최대 2000 |

**응답 200** — 마커 렌더링에 필요한 최소 필드만 내려준다
```json
{
  "items": [
    {
      "id": 4821,
      "species": "water_deer",
      "lat": 37.5665123,
      "lng": 126.9779456,
      "thumbnailUrl": "https://cdn.waildscope.io/det/2026/07/22/abc123_thumb.jpg",
      "detectedAt": "2026-07-22T01:21:44Z"
    }
  ],
  "truncated": false
}
```

`truncated: true`면 `limit`에 걸려 일부만 반환된 것이다. 앱은 "더 확대하세요" 안내를 띄운다.

---

### 5.4 대시보드 요약

```
GET /dashboard?teamId=1
```

대시보드 상단 지표 4개. 개별 API를 4번 부르지 않도록 묶었다.

**응답 200**
```json
{
  "onlineCount": 2,
  "totalRobotCount": 3,
  "todayDetectionCount": 47,
  "individualCount": 12,
  "unassignedCount": 8
}
```

---

## 6. 개체 (선택 기능)

> 1차 구현에서는 `individualId`가 전부 `null`이어도 무방하다.
> 이 섹션은 2차(연구자 수동 지정) 단계에서 붙인다.

### 6.1 개체 목록

```
GET /individuals?teamId=1&species=water_deer
```

**응답 200**
```json
{
  "items": [
    {
      "id": 31,
      "species": "water_deer",
      "speciesLabel": "고라니",
      "label": "deer_3",
      "nickname": "뿔 갈라진 고라니",
      "thumbnailUrl": "https://cdn.waildscope.io/ind/31.jpg",
      "seenCount": 17,
      "firstSeenAt": "2026-06-20T22:10:00Z",
      "lastSeenAt": "2026-07-22T01:21:44Z"
    }
  ]
}
```

---

### 6.2 개체 생성

```
POST /individuals
```

**요청**
```json
{
  "teamId": 1,
  "species": "water_deer",
  "nickname": "뿔 갈라진 고라니",
  "detectionId": 4821
}
```

`label`(`deer_3`)은 서버가 자동 생성한다. `detectionId`를 주면 그 감지를 곧바로 이 개체에 연결하고 대표 사진으로 삼는다.

**응답 201**
```json
{
  "id": 31,
  "species": "water_deer",
  "label": "deer_3",
  "nickname": "뿔 갈라진 고라니",
  "seenCount": 1
}
```

---

### 6.3 개체 수정

```
PATCH /individuals/{individualId}
```

**요청**
```json
{ "nickname": "뿔 갈라진 수컷" }
```

`label`은 변경할 수 없다.

**응답 200** — 6.1 항목과 동일 구조

---

### 6.4 감지에 개체 지정 ★

```
PATCH /detections/{detectionId}/individual
```

**요청**
```json
{ "individualId": 31 }
```

해제하려면 `null`을 보낸다.
```json
{ "individualId": null }
```

**응답 200**
```json
{
  "detectionId": 4821,
  "individualId": 31,
  "individualLabel": "deer_3"
}
```

지정 시 `animal_individuals`의 `seenCount`, `lastSeenAt`, `firstSeenAt`을 함께 갱신한다.

---

### 6.5 개체 병합

```
POST /individuals/{individualId}/merge
```

`deer_3`과 `deer_7`이 알고 보니 같은 개체일 때.

**요청**
```json
{ "targetIndividualId": 31 }
```

`{individualId}`의 모든 감지를 `targetIndividualId`로 옮기고, 원본은 `status = 'MERGED'` + `merged_into_id`로 남긴다. **삭제하지 않는다** — 판단 이력을 보존한다.

**응답 200**
```json
{
  "mergedFrom": 44,
  "mergedInto": 31,
  "movedDetectionCount": 6
}
```

---

## 7. WebSocket — 실시간 조종

```
wss://{host}/ws/control
```

연결 시 헤더에 `Authorization: Bearer {accessToken}`.

### 7.1 앱 → 서버

**조종 시작**
```json
{ "type": "CONTROL_START", "robotUid": "robot-001" }
```

**이동** — 조이스틱 누르는 동안 100ms 간격
```json
{ "type": "MOVE", "robotUid": "robot-001", "linear": 0.5, "angular": -0.2 }
```
`linear`/`angular` 각 −1.0~1.0. 손을 떼면 `{linear: 0, angular: 0}` 1회 전송.

> 🔴 **미결 — 펌웨어 팀 합의 대기.** → `TODO.md` **B-2**
> `CLAUDE.md`의 MQTT 계약은 `{"speed": -255~255, "turn": -255~255}` 로 **단위가 다르다.**
> 앱→서버를 `-1.0~1.0`으로 두고 서버가 MQTT 발행 시 `-255~255`로 변환하는 안이 유력하지만,
> **아직 확정 아니다.** 라파팀과 규격을 맞추기 전에는 이 부분을 구현하지 않는다.

**이산 명령**
```json
{ "type": "COMMAND", "robotUid": "robot-001", "command": "STOP" }
```
`command`: `STOP` / `CAPTURE` / `RETURN`

> 🔴 **E-stop이 이 명세에 빠져 있다.** → `TODO.md` **B-2**
> `CLAUDE.md`는 `robot/{robotId}/estop`을 **별도 토픽**으로 두고 "일반 명령보다 우선",
> "팀원이면 누구나 호출 가능(안전 우선)"으로 정의한다.
> 위 `COMMAND: STOP`은 일반 명령 큐를 타므로 **"우선"이 아니다.**
> 안전 규칙 3번을 만족하려면 별도 경로가 필요하다. 설계 확정 후 추가한다.

**하트비트** — 3초 간격 필수
```json
{ "type": "PING", "robotUid": "robot-001" }
```
10초간 PING이 없으면 세션이 자동 해제된다.

**조종 종료**
```json
{ "type": "CONTROL_END", "robotUid": "robot-001" }
```

---

### 7.2 서버 → 앱

**조종 획득**
```json
{
  "type": "CONTROL_GRANTED",
  "robotUid": "robot-001",
  "sessionId": 512,
  "startedAt": "2026-07-22T01:30:00Z",
  "reacquired": false
}
```

`reacquired: true`면 기존 자기 세션을 이어받은 것이다(앱 재시작 등). 앱은 경과 시간을 `startedAt` 기준으로 이어서 표시한다.

**조종 거절** — 화면 10으로 이동
```json
{
  "type": "CONTROL_DENIED",
  "robotUid": "robot-001",
  "reason": "OCCUPIED",
  "occupiedBy": "이박사"
}
```
`reason`: `OCCUPIED` / `OFFLINE` / `FORBIDDEN`

**로봇 상태** — 10초 간격
```json
{
  "type": "ROBOT_STATUS",
  "robotUid": "robot-001",
  "status": "ONLINE",
  "batteryLevel": 78
}
```

**위치** — 5초 간격
```json
{
  "type": "ROBOT_GPS",
  "robotUid": "robot-001",
  "lat": 37.5665123,
  "lng": 126.9779456,
  "heading": 271.30,
  "speed": 0.85
}
```

**명령 응답**
```json
{
  "type": "COMMAND_ACK",
  "cmdId": "550e8400-e29b-41d4-a716-446655440000",
  "command": "CAPTURE",
  "status": "OK",
  "message": null
}
```
`status`: `OK` / `FAILED` / `TIMEOUT`

**감지 발생** — 조종 중 실시간 알림
```json
{
  "type": "DETECTION",
  "detectionId": 4822,
  "robotUid": "robot-001",
  "species": "water_deer",
  "speciesLabel": "고라니",
  "confidence": 0.91,
  "thumbnailUrl": "https://cdn.waildscope.io/det/2026/07/22/ghi789_thumb.jpg"
}
```

**세션 종료**
```json
{
  "type": "SESSION_ENDED",
  "robotUid": "robot-001",
  "reason": "TIMEOUT"
}
```
`reason`: `USER_END` / `TIMEOUT` / `DISCONNECT` / `FORCED` / `VIDEO_LOST`

**에러**
```json
{
  "type": "ERROR",
  "code": "SESSION_TIMEOUT",
  "message": "조종 세션이 만료되었습니다"
}
```

---

### 7.3 세션 규칙 ★시연 대응 반영

**설계 원칙**: 락을 빼지 않고 **회수를 쉽게** 만든다. 락을 제거하면 동시 조종만 풀리는 게 아니라 "끊겼을 때 어느 로봇을 세워야 하는지" 근거가 같이 사라진다.

| # | 규칙 | 값 |
|---|---|---|
| 1 | 한 로봇에 동시 조종자 | **1명** |
| 2 | 앱 PING 주기 | **3초** |
| 3 | 세션 타임아웃 | **10초** (마지막 PING 기준) |
| 4 | 좀비 정리 스케줄러 | 5초 주기 |
| 5 | WebSocket 끊김 | 즉시 `STOP` 발행 + 세션 해제 |

원안(PING 10초 / 타임아웃 30초)에서 줄였다. 시연 중 앱이 죽었을 때 30초를 기다리면 로봇을 아예 못 움직인다.

**같은 사용자는 항상 재획득한다.**

앱 재시작, 화면 전환, 네트워크 순단 후 재접속 시 자기 세션을 그대로 이어받는다. 거절하지 않는다.

```java
public SessionResult acquire(String robotUid, Long userId) {
    var active = sessionMapper.findActiveByRobot(robotUid);

    if (active != null) {
        // 내 세션이면 이어받는다 (앱 재시작, 화면 복귀)
        if (active.getUserId().equals(userId)) {
            sessionMapper.refreshPing(active.getId());
            return SessionResult.granted(active.getId());
        }
        // 남의 세션인데 만료됐으면 회수
        if (active.getLastPingAt().isBefore(now().minusSeconds(10))) {
            sessionMapper.expire(active.getId());
        } else {
            return SessionResult.denied(active.getUserName());
        }
    }
    return SessionResult.granted(sessionMapper.insert(robotUid, userId));
}
```

시연 중 발생하는 문제의 대부분이 이 분기로 해결된다.

**MOVE는 DB에 저장하지 않는다.** 초당 10건이라 감사 로그로 남기면 하루 86만 행이 된다. `STOP`/`CAPTURE`/`RETURN`만 `robot_commands`에 기록한다.

---

### 7.4 강제 회수 (OWNER) ★신규

```
POST /robots/{robotUid}/control/force-release
```

세션이 꼬였을 때의 **비상구**다. OWNER가 다른 사람의 ACTIVE 세션을 무조건 해제한다.

**요청 본문 없음**

**응답 200**
```json
{
  "robotUid": "robot-001",
  "releasedSessionId": 512,
  "releasedFrom": "이박사"
}
```

해제할 세션이 없었으면 `releasedSessionId: null`로 200을 반환한다(멱등).

**서버 동작 순서**

1. `control_sessions.status = 'FORCED'`, `end_reason = 'FORCED'`
2. 로봇에 `STOP` 발행 (QoS 1)
3. 기존 조종자의 WebSocket에 `SESSION_ENDED { reason: "FORCED" }` 전송

**에러**: `REQUIRE_OWNER` 403, `ROBOT_NOT_FOUND` 404

> 원래 강제 회수의 필요성 자체가 미결이었으나, 시연 리스크 때문에 **필요**로 확정한다.

---

### 7.5 안전 계층

락은 서버 쪽 장치다. 서버를 신뢰하지 않는 방어선이 아래에 하나 더 있다.

| 계층 | 담당 | 동작 |
|---|---|---|
| 1 | 앱 | WebSocket 끊기면 조이스틱 비활성 |
| 2 | Spring | 세션 해제 시 `STOP` 발행 |
| 3 | **라즈베리파이 워치독** | **MOVE 500ms 미수신 시 자동 정지** |

**3번이 최종 방어선이다.** 서버가 죽든 락이 꼬이든 네트워크가 끊기든 로봇은 반드시 멈춘다. 이게 동작하면 락 실패는 "불편"이지 "위험"이 아니다.

> ⚠️ **착수 전 펌웨어 팀에 확인할 것**: MOVE 500ms 미수신 시 자동 정지가 구현되어 있는가.
> 이게 없는 상태에서 락까지 느슨하게 하면 물리적 사고로 이어진다. → `TODO.md` **B-3**

> 🔴 영상 끊김 시 조종 차단 여부는 미결정이다. → `TODO.md` **B-7**
> 차단하기로 하면 서버가 `SESSION_ENDED { reason: "VIDEO_LOST" }`를 보낸다.

---

## 8. 화면 ↔ API 대응표

프론트가 화면별로 뭘 호출해야 하는지.

| 화면 | 호출 |
|---|---|
| 01 로그인 | `POST /auth/google` → `GET /teams` + `GET /invitations` (병렬) ※ `credentials: include` 필수 |
| 02 대기 (초대 없음) | `GET /invitations` (재조회 버튼) |
| 03 대기 (초대 있음) | `GET /invitations` → `POST /invitations/{id}/accept` |
| 04 팀 만들기 | `POST /teams` |
| 05 대시보드 | `GET /dashboard` + `GET /robots` + `GET /detections?size=3` |
| 06 팀 관리 | `GET /teams/{id}` + `/members` + `/invitations` + `GET /robots` |
| 07 팀원 초대 | `POST /teams/{id}/invitations`, `DELETE /invitations/{id}` |
| 08 로봇 등록 | `POST /robots` |
| 09 실시간 조종 | `GET /robots/{uid}/stream-token` + WebSocket |
| 10 조종 거절 | (WebSocket `CONTROL_DENIED` 수신) + `POST /robots/{uid}/control/force-release` (OWNER만) |

> 화면 10에서 OWNER에게는 `강제 회수` 버튼을 추가로 노출한다. MEMBER에게는 숨긴다.
>
> ⚠️ **조종 거절은 HTTP 409가 아니라 WebSocket `CONTROL_DENIED` 메시지다.**
> `CONTROL_START` 자체가 WS 메시지라 HTTP 응답이 나올 수 없다.
> 에러 코드 표의 `CONTROL_OCCUPIED` 409는 **로봇 삭제(4.5)에서만** 쓴다.

---

## 9. 구현 순서 (백엔드)

의존 순서다. 이 순서대로 하면 앞 단계가 뒷 단계를 막지 않는다.

| 순서 | 그룹 | 개수 | 비고 |
|---|---|---|---|
| 0 | **응답 포맷 `error{code}` 전환** | — | ★ 제일 먼저. `TODO.md` A-1 |
| 1 | 인증 | 4 | 구현완료 (A-1·A-2 반영 필요) |
| 2 | 팀 + 초대 | 14 | 온보딩 흐름 전체 |
| 3 | 로봇 | 7 | `RobotAccessValidator` 먼저 |
| 4 | 감지 조회·대시보드 | 5 | 5.1~5.4 + 6.4 |
| 5 | **감지 수신** (5.0) | 1 | 🔴 AI팀 합의 대기 (`TODO.md` B-1) |
| 6 | WebSocket 조종 | — | 🔴 MOVE 규격·워치독 확인 후 (B-2, B-3) |
| 7 | 개체 | 4 | 2차로 미뤄도 됨 |

**총 REST 35개 + WebSocket 1채널.** 개체(4개)를 빼면 1차 범위는 31개다.

**5번과 6번은 외부 팀 합의로 막혀 있다.** 그동안 2~4번을 진행한다.

---

## 10. 변경 이력

| 버전 | 날짜 | 변경 |
|---|---|---|
| v0.1 | 2026-07-22 | 최초 작성 |
| v0.2 | 2026-07-22 | 세션 규칙 시연 대응 (PING 3초 / 타임아웃 10초), 같은 사용자 재획득 허용, 강제 회수 API 추가, 안전 계층 명시 |
| v0.3 | 2026-07-22 | **인증을 httpOnly 쿠키 방식으로 확정** (body에서 `refreshToken`·`expiresIn`·`isNewUser` 제거, 0.4 토큰 정책 추가). 감지 수신 5.0 자리 확보(AI팀 합의 대기). MOVE 단위·E-stop 미결 명시. 조종 거절 = WebSocket으로 통일. 목록 응답 두 종류 구분. 없는 문서(`INTERFACE_SPEC.md`) 참조 제거 → `TODO.md` |

> 규약이 바뀌면 코드보다 이 문서를 먼저 고치고 프론트에 공유한다.
