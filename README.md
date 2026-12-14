# wAIld scope

**이동형 AI 로봇으로 야생동물을 탐지하고, 웹에서 관측 기록을 검수·분석하는 7인 팀 프로젝트입니다.**

## 프로젝트 소개

고정형 트랩 카메라는 설치 위치와 촬영 각도에 따라 사각지대가 생깁니다. 촬영 뒤에도 연구자는 사진을 확인해 종과 발견 시각을 수기로 기록하고, 분석에 쓸 수 있도록 다시 집계해야 합니다. wAIld scope는 이동형 로봇으로 관측 범위를 넓히고, AI가 분석한 결과를 연구자가 웹에서 확인하고 정정할 수 있도록 만들었습니다. [프로젝트 기획서](docs/wAIld_scope_기획서_수정.docx)

### 관측 데이터가 웹에 표시되기까지

1. **현장 관측** — 무한궤도 로봇이 AprilTag 표식을 따라 이동합니다. Jetson에서 실행되는 YOLO가 카메라 영상에서 동물을 탐지하고, Raspberry Pi가 관측 이벤트를 수집 서버로 보냅니다.
2. **AI 분석** — Core AI가 탐지 이미지의 종을 분류하고, 이전에 관측한 개체인지 판단하는 재식별(Re-ID)을 수행합니다. 관측 결과와 집계 데이터는 Spring 백엔드에 전달됩니다.
3. **연구자 검수와 분석** — 연구자는 웹에서 관측 이미지를 검수해 종을 정정하거나 오탐으로 처리하고, 탐지 위치와 시간대별 활동을 확인합니다. 검수 결과는 분석 파이프라인에 다시 반영됩니다.

브라우저는 LiveKit을 통해 로봇의 실시간 영상을 받고 조종 명령을 보냅니다.

### 저장소 구성

| 구성 요소 | 역할과 기술 |
| --- | --- |
| [웹 프런트엔드](react_frontend/) | 연구팀 대시보드, 관측 데이터 검수·시각화, 로봇 관제. React, TypeScript, React Router, Kakao Maps, LiveKit |
| [백엔드](java_backend/) | 인증, 팀과 로봇 관리, 관측·통계 API, 영상 세션 관리. Java 17, Spring Boot, MyBatis, MySQL |
| [로봇](embedded_device/README.md)과 [엣지 AI](edge_ai/README.md) | 라즈베리파이 주행 제어와 영상 송출, Jetson에서 YOLO 탐지와 AprilTag 인식. Python, MQTT |
| [Core AI](core_ai/README.md) | 종 분류, 개체 재식별, 관측 데이터 집계. BioCLIP 2.5, MegaDescriptor, FastAPI, ClickHouse, dbt, Airflow |
| [이미지 수집](image_collector/README.md)과 [텔레메트리 수집](telemetry_ingestion/README.md) | 탐지 이미지와 로봇 상태 데이터를 적재하는 Go 서비스. AWS S3, AWS SQS, ClickHouse |

## 내가 맡은 작업

7인 팀 **담비**에서 **웹 프런트엔드 전체**를 맡았습니다. 로그인과 팀 설정부터 로봇 관제, 탐지 검수, 통계 분석까지 연구자가 사용하는 화면과 API 연동을 구현했습니다.

### 화면과 기능

- **로그인과 팀 운영** — Google 로그인과 이메일·비밀번호 로그인을 연동하고, 팀 생성과 코드 기반 가입 신청, 신청 승인, 팀원 권한 관리, 팀 전환 화면을 구현했습니다. [로그인](react_frontend/src/pages/Login.tsx) · [팀 관리](react_frontend/src/pages/TeamManage.tsx)
- **대시보드** — 선택한 팀의 로봇 현황, 최근 탐지, 주간 탐지 추이와 히트맵을 한 화면에 표시했습니다. 카드별 API 요청을 병렬로 처리해 일부 조회가 실패해도 성공한 결과를 표시하도록 구성했습니다. [대시보드](react_frontend/src/pages/Home.tsx)
- **실시간 로봇 관제** — LiveKit 영상 재생과 세션 시작·종료를 연동하고, 권한이 있는 사용자가 키보드나 화면의 방향 버튼으로 조종하고 자율주행 모드를 전환할 수 있도록 구현했습니다. [로봇 관제](react_frontend/src/pages/RobotManage.tsx) · [영상 플레이어](react_frontend/src/components/RobotVideoPlayer.tsx)
- **탐지 조회와 검수** — 탐지 피드에 종·로봇·검수 상태 필터를 만들고, Kakao Maps에서 개별 탐지 위치와 밀도를 마커와 히트맵으로 표시했습니다. 대시보드·피드·지도에서 같은 상세 모달로 사진을 확인하고, 검수 완료·종 정정·오탐 처리 결과가 화면에 반영되도록 구현했습니다. [탐지 피드](react_frontend/src/pages/DetectionFeed.tsx) · [지도](react_frontend/src/pages/DetectionMap.tsx) · [검수 모달](react_frontend/src/components/DetectionModal.tsx)
- **통계와 리포트** — 종별 분포, 시간대별 활동, 로봇별 탐지량과 검수 현황을 차트로 구현했습니다. 조건에 맞는 관측 데이터를 CSV로 내려받고, 날짜별 일일 리포트를 볼 수 있도록 연동했습니다. [통계](react_frontend/src/pages/Stats.tsx) · [일일 리포트](react_frontend/src/pages/DailyReport.tsx)

### 공통 처리

- **공통 레이아웃** — 상단 바와 사이드바를 공통 컴포넌트로 만들고, 화면 너비에 따라 메뉴와 주요 페이지의 배치가 바뀌도록 CSS를 구성했습니다. [사이드바](react_frontend/src/components/SideNavBar.tsx) · [대시보드 스타일](react_frontend/src/pages/Home.css)
- **인증 상태** — 여러 API 요청이 액세스 토큰 만료로 동시에 실패하면 재발급 요청을 한 번만 보내고, 새 토큰으로 실패한 요청을 한 번씩 재시도하도록 공통 API 클라이언트를 구현했습니다. [API 클라이언트](react_frontend/src/api/client.ts)
- **선택한 팀 유지** — React Context와 `sessionStorage`를 사용해 페이지를 이동하거나 새로고침한 뒤에도 선택한 팀을 유지했습니다. [팀 선택 상태](react_frontend/src/context/SelectedTeamContext.tsx)

## 프런트엔드 실행

Node.js 22(CI 기준)와 npm이 필요합니다. 저장소 루트에서 아래 명령으로 환경 변수 파일을 준비합니다.

```sh
cd react_frontend
npm ci
cp .env.example .env.local
```

[환경 변수 예시](react_frontend/.env.example)를 참고해 `.env.local`을 설정합니다.

| 환경 변수 | 설정 값 |
| --- | --- |
| `REACT_APP_API_BASE_URL` | 실행 중인 Spring 백엔드 주소. 기본값은 `http://localhost:8080`입니다. |
| `REACT_APP_GOOGLE_CLIENT_ID` | Google 로그인용 웹 클라이언트 ID. 백엔드의 `GOOGLE_CLIENT_ID`와 같은 값을 사용합니다. |
| `REACT_APP_KAKAO_MAP_KEY` | 탐지 지도용 Kakao Maps JavaScript 키. Kakao 개발자 콘솔에 웹 앱의 도메인을 등록합니다. |

```sh
npm start
```

브라우저에서 [http://localhost:3000](http://localhost:3000)에 접속합니다. 로그인과 관측 데이터 조회에는 Spring 백엔드가 필요하며, 실시간 영상과 조종을 확인하려면 LiveKit과 로봇 연결이 필요합니다. 배포용 빌드는 `npm run build`로 생성합니다.

## 관련 문서

- [웹 화면 와이어프레임](docs/waildscope-와이어%20프레임%20%28PDF%29.pdf)
- [서비스 API 명세](docs/API_SPEC.md)
- [로봇과 웹 프런트엔드 연동 문서](embedded_device/docs/FRONTEND_HANDOFF.md)
