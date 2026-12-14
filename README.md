# ![wAIld scope · 이동형 AI 야생동물 모니터링](docs/readme/cover.webp)

<p align="center">
  <img src="docs/readme/tech-stack.png" width="775" alt="React 19, TypeScript, Spring Boot, Python, LiveKit, ClickHouse">
</p>

| 팀 | 서비스 형태 | 내 역할 |
| :--- | :--- | :--- |
| **담비 · 7명** | 이동형 관측 로봇과 웹 관제 | **웹 프런트엔드 전체** |

[🌿 프로젝트 소개](#프로젝트-소개) · [🔁 서비스 흐름](#서비스-흐름) · [✨ 주요 기능](#주요-기능) · [💻 내가 맡은 작업](#내가-맡은-작업) · [🧰 기술 스택](#기술-스택) · [▶ 실행](#프런트엔드-실행) · [📁 관련 문서](#관련-문서)

## 프로젝트 소개

고정형 트랩 카메라는 설치 위치와 촬영 각도에 따라 사각지대가 생깁니다. 촬영 뒤에도 연구자는 사진을 확인해 종과 발견 시각을 수기로 기록하고, 분석에 쓸 수 있도록 다시 집계해야 합니다.

**wAIld scope**는 관측 지점을 옮길 수 있는 로봇과 야생동물 관측 데이터를 다루는 웹 서비스를 연결합니다. 로봇이 동물을 탐지하면 AI가 종을 분류하고, 연구자는 웹에서 관측 사진을 검수한 뒤 지도와 통계로 출현 패턴을 살펴볼 수 있습니다. [프로젝트 기획서](docs/wAIld_scope_기획서_수정.docx)

## 서비스 흐름

![현장 탐지 → AI 분석 → 탐지 검수 → 관측 분석. 실시간 영상과 주행 명령은 LiveKit으로 연결합니다.](docs/readme/service-flow.png)

- **로봇에서 서버로** — Jetson이 카메라 영상에서 동물을 탐지하면 Raspberry Pi가 관측 이벤트를 전송합니다. Core AI는 종을 분류하고 이전에 관측한 개체인지 판단하는 재식별(Re-ID)을 수행한 뒤, 관측 결과와 집계 데이터를 Spring 백엔드에 전달합니다.
- **검수에서 분석으로** — 연구자가 사진을 보고 종을 정정하거나 오탐으로 처리하면, 검수 결과가 분석 파이프라인에 다시 반영됩니다.

## 주요 기능

<table width="100%">
  <tr>
    <td width="50%" valign="top">
      <strong>🎥 실시간 로봇 관제</strong>
      <ul>
        <li>로봇 카메라 영상과 연결 상태 확인</li>
        <li>조종 권한에 따른 수동 주행과 자율주행 전환</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <strong>🔍 탐지 피드와 검수</strong>
      <ul>
        <li>종, 로봇, 검수 상태별 관측 기록 필터링</li>
        <li>탐지 이미지 확인 후 검수 완료·종 정정·오탐 처리</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td valign="top">
      <strong>🗺️ 지도와 통계</strong>
      <ul>
        <li>탐지 위치는 마커로, 밀도는 히트맵으로 확인</li>
        <li>주간 추이, 종별 분포, 시간대별 탐지 활동 조회</li>
      </ul>
    </td>
    <td valign="top">
      <strong>📋 조사 기록과 팀 관리</strong>
      <ul>
        <li>날짜별 일일 리포트 조회와 관측 데이터 CSV 저장</li>
        <li>팀 생성, 가입 신청·승인, 팀원 권한과 로봇 관리</li>
      </ul>
    </td>
  </tr>
</table>

## 내가 맡은 작업

7인 팀 **담비**에서 **웹 프런트엔드 전체**를 맡았습니다. React와 TypeScript로 화면과 공통 컴포넌트를 구현하고, Spring REST API와 LiveKit을 연동했습니다.

### 담당 화면

| 화면 | 구현한 작업 | 코드 |
| :--- | :--- | :--- |
| 로그인과 팀 운영 | Google 및 이메일 로그인, 팀 생성·가입, 팀 전환과 권한에 따른 관리 화면 | [로그인](react_frontend/src/pages/Login.tsx) · [팀 관리](react_frontend/src/pages/TeamManage.tsx) |
| 대시보드 | 팀별 로봇 현황, 최근 탐지, 주간 추이 차트와 히트맵 | [대시보드](react_frontend/src/pages/Home.tsx) |
| 실시간 관제 | 영상 재생, 접속 상태 표시, 키보드와 화면 방향 버튼을 통한 조종 | [로봇 관리](react_frontend/src/pages/RobotManage.tsx) · [영상 플레이어](react_frontend/src/components/RobotVideoPlayer.tsx) |
| 탐지와 지도 | 필터와 페이지 이동, Kakao Maps 마커·히트맵, 상세 검수 모달 | [탐지 피드](react_frontend/src/pages/DetectionFeed.tsx) · [지도](react_frontend/src/pages/DetectionMap.tsx) |
| 통계와 리포트 | 종·시간대·로봇별 차트, 검색 조건에 따른 CSV 다운로드, 날짜별 리포트 | [통계](react_frontend/src/pages/Stats.tsx) · [일일 리포트](react_frontend/src/pages/DailyReport.tsx) |

### 핵심 구현

- **영상 세션과 조종 입력** — 사용자가 영상 보기를 요청하면 LiveKit 세션을 열고, 관제 화면을 벗어나면 구독과 세션을 정리했습니다. 키보드와 화면 방향 버튼의 입력을 공통으로 처리하고, 조종 권한이 있을 때 주행 명령을 전송하도록 구현했습니다. [영상 플레이어](react_frontend/src/components/RobotVideoPlayer.tsx)
- **검수 화면 재사용** — 대시보드·탐지 피드·지도에서 같은 상세 모달을 사용했습니다. 검수를 저장하면 모달에 결과를 바로 표시하고, 탐지 피드에서는 목록도 다시 불러오도록 구현했습니다. [검수 모달](react_frontend/src/components/DetectionModal.tsx) · [탐지 피드](react_frontend/src/pages/DetectionFeed.tsx#L415)
- **인증과 팀 상태 유지** — 여러 API 요청이 토큰 만료로 동시에 실패해도 재발급 요청은 한 번만 보내도록 구현했습니다. React Context와 `sessionStorage`를 사용해 새로고침 뒤에도 선택한 팀을 유지했습니다. [API 클라이언트](react_frontend/src/api/client.ts) · [팀 선택 상태](react_frontend/src/context/SelectedTeamContext.tsx)
- **공통 레이아웃과 부분 실패 처리** — 상단 바와 사이드바를 공통으로 사용하고 화면 너비에 맞춰 배치를 바꿨습니다. 대시보드 API는 병렬로 호출해 일부 요청이 실패해도 받은 데이터는 표시하도록 구성했습니다. [사이드바](react_frontend/src/components/SideNavBar.tsx) · [대시보드 조회](react_frontend/src/pages/Home.tsx#L193)

## 기술 스택

| 영역 | 기술 | 코드 및 문서 |
| :--- | :--- | :--- |
| 웹 프런트엔드 | React 19, TypeScript, React Router, Kakao Maps, LiveKit | [`react_frontend/`](react_frontend/) |
| 운영 백엔드 | Java 17, Spring Boot, MyBatis, MySQL | [`java_backend/`](java_backend/) |
| 로봇과 엣지 AI | Raspberry Pi, Jetson, YOLO, AprilTag, MQTT | [로봇 제어](embedded_device/README.md) · [엣지 AI](edge_ai/README.md) |
| AI와 데이터 분석 | FastAPI, BioCLIP 2.5, MegaDescriptor, ClickHouse, dbt, Airflow | [Core AI](core_ai/README.md) |
| 이미지·텔레메트리 수집 | Go, AWS S3, AWS SQS, ClickHouse | [이미지 수집](image_collector/README.md) · [텔레메트리 수집](telemetry_ingestion/README.md) |

## 프런트엔드 실행

Node.js 22(CI 기준)와 npm을 준비한 뒤, 저장소 루트에서 실행합니다.

```sh
cd react_frontend
npm ci
cp .env.example .env.local
```

| 환경 변수 | 설정 값 |
| :--- | :--- |
| `REACT_APP_API_BASE_URL` | Spring 백엔드 주소. 기본값은 `http://localhost:8080`입니다. |
| `REACT_APP_GOOGLE_CLIENT_ID` | Google 로그인용 웹 클라이언트 ID. 백엔드의 `GOOGLE_CLIENT_ID`와 동일하게 설정합니다. |
| `REACT_APP_KAKAO_MAP_KEY` | Kakao Maps JavaScript 키. Kakao 개발자 콘솔에 웹 앱 도메인을 등록합니다. |

[환경 변수 예시](react_frontend/.env.example)를 참고해 `.env.local`을 채운 뒤 `npm start`를 실행하고 [localhost:3000](http://localhost:3000)에 접속합니다. 로그인과 관측 데이터 조회에는 Spring 백엔드가 필요합니다. 실시간 영상과 조종에는 LiveKit과 연결된 로봇이 필요합니다. 배포용 빌드는 `npm run build`로 생성합니다.

## 관련 문서

- [중간 발표 자료](docs/wAIld%20scope%20중간발표%20자료.pdf)
- [웹 화면 와이어프레임](docs/waildscope-와이어%20프레임%20%28PDF%29.pdf)
- [서비스 API 명세](docs/API_SPEC.md)
- [로봇과 웹 프런트엔드 연동 문서](embedded_device/docs/FRONTEND_HANDOFF.md)
