# push 절차

> ⚠️ **2026-08-03 기준 이 문서의 subtree 절차는 더 이상 유효하지 않다.**
>
> 이날 `edge_ai/`를 젯슨 통합본으로 **통째로 교체**했다. subtree 연결(3단계에서
> 만든 `wildscope` remote)이 끊겼으므로 `git subtree pull`은 충돌만 낸다.
> 개인 저장소 `Freather/wildscope-inference`는 아직 이 교체 내용을 반영하지 않았다.
>
> 지금 작업 기준은 **젯슨의 `~/wildscope-edge`** 이고, 팀 반영은 이 저장소
> `feat/edge-ai` 브랜치에 직접 커밋하는 방식이다. 개인 저장소를 다시 정본으로
> 쓰려면 먼저 wildscope-inference를 현재 `edge_ai/` 내용으로 맞춘 뒤, 아래 3단계를
> `subtree add`부터 새로 수행해야 한다.
>
> 아래 내용은 그때까지 **이력 참고용**으로만 남겨둔다.

---

로컬 저장소는 커밋 23개로 정리돼 있다. 이제 두 곳으로 보낸다.

| 대상 | 위치 | 모양 |
|---|---|---|
| 개인 | `github.com/Freather/wildscope-inference` | 최상위에 그대로 |
| 팀 | `lab.ssafy.com/.../S15P11D103` | 최상위 `edge_ai/`, 브랜치 `feat/edge-ai` |

명령은 **Git Bash**에서 실행한다.

> PowerShell을 쓴다면 줄바꿈 문자가 다르다. Bash는 `\`, PowerShell은 백틱이다.
> 아래 명령에는 줄바꿈을 쓰지 않았으니 어느 쪽에서든 그대로 붙여넣으면 된다.
> 단 경로 표기는 다르다 — Bash `/c/Users/...`, PowerShell `C:\Users\...`.

---

## 1단계 — 개인 레포로 push

빈 레포로 만들어 뒀으므로 그대로 올라간다.

```bash
cd /c/Users/박민정/Desktop/wildscope-inference

git remote -v          # origin이 wildscope-inference를 가리키는지 확인
git push -u origin master
```

빈 레포에 처음 push하면 그 브랜치가 자동으로 기본 브랜치가 된다.

인증을 아직 안 했다면 먼저:

```bash
winget install --id GitHub.cli
gh auth login          # GitHub.com -> HTTPS -> Yes -> 브라우저 로그인
```

확인: 브라우저에서 레포를 열어 커밋 23개와 두 갈래 히스토리가 보이면 성공.

---

## 2단계 — 팀 레포에 브랜치 파기

팀 레포를 **별도 폴더에** 클론한다. 지금 폴더와 섞으면 안 된다.

```bash
cd /c/Users/박민정/Desktop
git clone https://lab.ssafy.com/s15-webmobile3-sub1/S15P11D103.git
cd S15P11D103

git branch -a          # 기존 브랜치 확인 (develop이 있으면 거기서 파는 게 맞다)
```

기준 브랜치를 확인한 뒤 브랜치를 판다. `develop`이 있으면 그 위에서, 없으면 기본 브랜치에서.

```bash
git switch develop 2>/dev/null || git switch master   # 둘 중 있는 쪽
git pull
git switch -c feat/edge-ai
```

---

## 3단계 — 통합본을 edge/ 하위로 넣기

로컬 폴더를 원격처럼 붙여서 subtree로 가져온다. 네트워크를 타지 않아 빠르고,
**히스토리 23개가 그대로 따라온다.**

```bash
git remote add wildscope /c/Users/박민정/Desktop/wildscope-inference
git fetch wildscope

git subtree add --prefix=edge_ai wildscope master -m "온디바이스 AI 파이프라인(AprilTag + 야생동물 탐지) 추가"
```

확인:

```bash
ls edge_ai                         # wildscope/ docs/ benchmark/ README.md ...
git log --oneline | head -5
```

---

## 4단계 — 팀 레포로 push

```bash
git push -u origin feat/edge-ai
```

그다음 SSAFY GitLab 웹에서 **Merge Request**를 만든다.

- source: `feat/edge-ai`
- target: `develop`
- 리뷰어에 임베디드 담당(최현우·황서현) 포함 — 아래 확인 요청이 Pi 쪽 건이다
- 제목 예: `온디바이스 AI 파이프라인 추가 (AprilTag + 야생동물 탐지)`

MR 본문에 넣을 것:

```
카메라 한 대로 도는 젯슨 온디바이스 파이프라인입니다.
차량 상태에 따라 주행 중에는 AprilTag, 정차 중에는 야생동물 탐지로 전환합니다.

- 진입점: edge_ai/wildscope/main.py
- 개요:   edge_ai/README.md

Pi 쪽 확인 필요
- 직결 대역이 명세서 §2(192.168.10.0/24)와 실제 구성(192.168.50.x)이 다릅니다.
  실제 구성이 맞고 명세 개정이 필요합니다. Pi의 mosquitto 바인딩 주소도 확인 부탁드립니다.
- 차량 주행/정차 신호 수신 방식(GPIO/시리얼/MQTT)이 미정이라 게이트가 stub입니다.
```

---

## 이후 작업 흐름

개인 폴더에서 계속 작업하고, 팀에 반영할 때만 subtree로 밀어 올린다.

```bash
# 개인 폴더에서
cd /c/Users/박민정/Desktop/wildscope-inference
git add -A && git commit -m "..." && git push origin master

# 팀 레포 폴더에서 최신 내용 끌어오기
cd /c/Users/박민정/Desktop/S15P11D103
git switch feat/edge-ai
git fetch wildscope
git subtree pull --prefix=edge_ai wildscope master
git push origin feat/edge-ai
```

---

## 주의

- `src-apriltag` / `src-detection` remote는 **원본 참고용**이다. 여기로 push하면
  원래의 개별 저장소가 통합본으로 덮어씌워진다. 쓰지 말 것.
- 모델 가중치(`.pt`, `.engine`)는 `.gitignore`에 있다. 실수로 `git add -f` 하지 말 것 —
  용량이 크고 `.engine`은 장비마다 다시 만들어야 해서 공유 자체가 무의미하다.
