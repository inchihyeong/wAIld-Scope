# 팀 나가기 / 팀 삭제 API 구현 요청

> **대상**: `java_backend/` 담당자
> **작성 배경**: 팀 관리 화면(`TeamManage.tsx`)에 "팀 나가기"·"팀 삭제" 버튼이 없습니다.
> 조사해보니 **둘의 상태가 다릅니다** — 팀 나가기는 백엔드가 이미 구현돼 있고 프론트만 안 붙어 있는
> 상태이고, 팀 삭제는 백엔드에도 아예 없는 상태입니다. 이 문서는 **팀 삭제 쪽에만 백엔드 작업이
> 필요하다**는 걸 확인하고, 그 작업 범위를 정리한 것입니다. 프론트 연동은 이 문서를 쓴 쪽에서
> 별도로 진행합니다.

---

## 1. 팀 나가기 — 백엔드 작업 없음 (이미 구현됨)

- `DELETE /api/v1/teams/{teamId}/members/me` — [TeamController.java:88-93](../java_backend/src/main/java/com/waildscope/backend/domain/team/controller/TeamController.java)
- [TeamService.leave():118-125](../java_backend/src/main/java/com/waildscope/backend/domain/team/service/TeamService.java) — OWNER는 `LAST_OWNER`(409)로 거부, MANAGER/MEMBER는 제약 없이 나감(`team_members` 행 삭제).

**여기는 손댈 게 없습니다.** 혹시 동작이 이 설명과 다르면(예: OWNER도 나가진다, 에러 코드가 다르다) 알려주세요 — 그 경우에만 버그로 다룹니다.

---

## 2. 팀 삭제 — 신규 구현 필요

### 2.1 현재 상태

- `TeamController`/`TeamService`/`TeamMapper` 어디에도 팀 삭제 메서드가 없습니다.
- `Team.deletedAt` 필드는 존재하지만([Team.java:23](../java_backend/src/main/java/com/waildscope/backend/domain/team/vo/Team.java)), 이 컬럼을 채우는 UPDATE는 코드베이스 어디에도 없는 죽은 컬럼입니다.
- `docs/API_SPEC.md`(저장소 내 v0.3)에도 팀 삭제 항목이 없습니다 — 3.10(팀 나가기)에서 바로 4장(로봇)으로 넘어갑니다.

### 2.2 참고할 기존 패턴 — 로봇 삭제

로봇은 이미 거의 같은 모양의 소프트 삭제가 구현돼 있어서, 이 패턴을 그대로 팀에 옮기면 됩니다.

- `DELETE /api/v1/robots/{robotUid}` — [RobotController.java:68-71](../java_backend/src/main/java/com/waildscope/backend/domain/robot/controller/RobotController.java)
- [RobotService.delete():125-131](../java_backend/src/main/java/com/waildscope/backend/domain/robot/service/RobotService.java):
  ```java
  public void delete(String robotUid, Long userId) {
      Robot robot = accessValidator.requireManage(robotUid, userId);
      if (controlSessionMapper.findLiveByRobotId(robot.getId()).isPresent()) {
          throw new BusinessException(ErrorCode.CONTROL_OCCUPIED);
      }
      robotMapper.softDelete(robotUid);
  }
  ```
- SQL은 단순합니다 — [RobotMapper.xml:135-140](../java_backend/src/main/resources/mapper/RobotMapper.xml):
  ```xml
  <update id="softDelete">
      UPDATE robots SET deleted_at = NOW()
      WHERE robot_uid = #{robotUid} AND deleted_at IS NULL
  </update>
  ```

팀도 같은 모양(`deleted_at = NOW()`)으로 충분합니다 — **하드 삭제는 하지 않습니다.**

### 2.3 제안하는 스펙

**`DELETE /api/v1/teams/{teamId}`**

| 항목 | 값 |
|---|---|
| 권한 | **OWNER 전용** — `teamService.requireOwner(teamId, userId)` 재사용 |
| 정상 응답 | `204` 또는 `ApiResponse<Void>` 200 (기존 `leave`/`removeMember`와 동일 패턴) |
| 동작 | `teams.deleted_at = NOW()` (소프트 삭제, 로봇과 동일) |

**삭제 전 막아야 하는 조건 (제안 — 3장 "결정 필요" 참고)**

이 팀에 **삭제되지 않은 로봇이 1대 이상 있으면 막습니다.** 로봇은 이미 자체 삭제 API가 있으니,
OWNER가 로봇을 먼저 다 지운 뒤에 팀을 지우게 하는 쪽이 "팀을 지웠더니 로봇도 조용히 같이
사라졌다"는 놀라움이 없어서 안전합니다.

```java
public void delete(Long teamId, Long userId) {
    requireOwner(teamId, userId);
    if (robotMapper.countActiveByTeamId(teamId) > 0) {
        throw new BusinessException(ErrorCode.TEAM_HAS_ROBOTS);
    }
    teamMapper.softDelete(teamId);
}
```

`robotMapper.countActiveByTeamId`는 신규 메서드(`WHERE team_id = ? AND deleted_at IS NULL`인 COUNT)가 필요합니다.

**팀원(`team_members`)은 신경 쓰지 않아도 됩니다** — OWNER 혼자 남았든 여럿 남았든, 팀 자체가 사라지면
`findSummariesByUserId`가 `t.deleted_at IS NULL`을 걸기 때문에([TeamMapper.xml:26](../java_backend/src/main/resources/mapper/TeamMapper.xml)) 모두의 목록에서 자동으로 빠집니다. `team_members` 행을 굳이 지울 필요는 없습니다(다만 아래 2.4의 `requireMember` 구멍은 반드시 고쳐야 합니다).

### 2.4 ⚠️ 발견한 버그 소지 — `requireMember`가 팀 삭제 여부를 안 봅니다

[TeamService.requireMember():132-141](../java_backend/src/main/java/com/waildscope/backend/domain/team/service/TeamService.java):
```java
public TeamRole requireMember(Long teamId, Long userId) {
    Optional<TeamRole> role = teamMemberMapper.findRole(teamId, userId);
    if (role.isPresent()) {
        return role.get();          // ← team_members 행만 보고 바로 통과
    }
    if (teamMapper.findById(teamId).isEmpty()) {   // findById는 deleted_at IS NULL 필터가 있음
        throw new BusinessException(ErrorCode.TEAM_NOT_FOUND);
    }
    throw new BusinessException(ErrorCode.FORBIDDEN_TEAM);
}
```
`team_members` 행이 남아있는 한, **팀이 삭제됐어도(`deleted_at`이 채워져도) `requireMember`는 그냥
통과시킵니다.** 이 메서드가 로봇 목록/감지 조회/통계/개체 관리 등 팀 관련 API 전체의 관문이라서,
**팀을 삭제해도 그 팀 멤버들은 계속 로봇을 보고 조종하고 데이터를 조회할 수 있게 됩니다.**

팀 삭제 기능을 만들 때 이것도 같이 고쳐야 실제로 "팀이 없어진다"가 됩니다. 예:
```java
Optional<TeamRole> role = teamMemberMapper.findRole(teamId, userId);
if (role.isPresent() && teamMapper.findById(teamId).isPresent()) {  // 팀이 살아있을 때만 통과
    return role.get();
}
```
(정확한 수정 방식은 담당자 판단에 맡깁니다 — `findById`를 두 번 타는 게 싫으면 `findRole` 자체를
`teams.deleted_at IS NULL` JOIN으로 바꿔도 됩니다.)

---

## 3. 결정이 필요한 것

이 저장소에는 `schema.sql`(정본, 팀 외 도메인의 FK 관계)이 없어서(`C:\ssafy\workspace\docs\`에 있다고
`CLAUDE.md`에 명시됨) 아래는 스키마를 보고 최종 판단해주세요.

1. **로봇이 남아있으면 막을지, 같이 소프트 삭제할지** — 위 2.3은 "막는다"를 제안했지만, 팀 삭제 자체가
   드문 관리 동작이라 로봇까지 자동으로 같이 지우는(cascade soft-delete) 방식도 나쁘지 않습니다.
   막는 쪽이 실수로 로봇째 날리는 사고를 방지하기엔 더 안전합니다.
2. **초대 코드(`join_code`)·대기 중인 초대·가입 신청** — 팀이 사라지면 이 값들로 신규 가입 시도가
   들어올 수 있는지 확인 필요. `join_code`는 `teams` 테이블 컬럼이라 팀이 소프트 삭제되면
   `findByJoinCode`가 `deleted_at IS NULL`을 걸므로([TeamMapper.xml:76](../java_backend/src/main/resources/mapper/TeamMapper.xml)) 자동으로 막힙니다 — 별도 처리 불필요해 보이지만 확인 부탁드립니다.
3. **감지(`detections`)·개체(`animal_individuals`) 데이터** — 로봇처럼 "지워도 감지 이력은 남는다"는
   원칙(API_SPEC 4.5)을 그대로 따르면 됩니다. 이 데이터들을 지우거나 익명화할 필요는 없다고 봅니다.

---

## 4. 필요한 에러 코드 추가

`java_backend/src/main/java/com/waildscope/backend/global/exception/ErrorCode.java`에 추가:

```java
TEAM_HAS_ROBOTS(HttpStatus.CONFLICT, "삭제되지 않은 로봇이 있어 팀을 삭제할 수 없습니다."),
```

(3.1에서 "로봇 남아있으면 cascade 삭제"로 정하면 이 에러 코드는 불필요합니다.)

`REQUIRE_OWNER`, `TEAM_NOT_FOUND`는 기존 코드를 그대로 재사용하면 됩니다.

---

## 5. 체크리스트

- [ ] 3장의 로봇 처리 방식(막기 vs cascade) 결정
- [ ] `TeamMapper.xml`에 `softDelete` 추가 (로봇과 동일한 `UPDATE ... SET deleted_at = NOW() WHERE ... deleted_at IS NULL`)
- [ ] (막기로 결정 시) `RobotMapper`에 `countActiveByTeamId` 추가
- [ ] `TeamService.delete(teamId, userId)` — OWNER 검증 + 로봇 조건 + 소프트 삭제
- [ ] `TeamController` — `DELETE /api/v1/teams/{teamId}`
- [ ] `ErrorCode.TEAM_HAS_ROBOTS` 추가 (필요 시)
- [ ] **`TeamService.requireMember` 수정 — 팀이 소프트 삭제되면 멤버여도 막히도록** (2.4, 별도 버그지만 이 작업과 묶어서 고치는 게 자연스러움)
- [ ] `integrationTest`로 `TeamMapperIT` 확인 (`CLAUDE.md`: 매퍼 XML 고치면 필수)
