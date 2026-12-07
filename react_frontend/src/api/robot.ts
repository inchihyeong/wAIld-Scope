import { apiFetch } from './client';

// API_SPEC 4.1. batteryLevel·lat·lng·lastSeenAt은 null이 올 수 있다 — MQTT status 구독을
// 아직 안 붙여서 전부 비어 있다. status 필드는 채울 경로가 없어 명세에서 아예 뺐다(v0.14) —
// 로봇 생존 여부는 GET /robots/{uid}/devices의 lastSeenAt(4.6.1)으로 판단한다.
export interface RobotSummaryResponse {
  id: number;
  robotUid: string;
  name: string;
  batteryLevel: number | null;
  lat: number | null;
  lng: number | null;
  lastSeenAt: string | null;
  occupiedBy: string | null;
  occupiedByMe: boolean;
}

// occupiedBy가 UI 분기의 핵심이다(4.1 표): null이면 조종 가능, 값이 있으면 타인 조종 중,
// occupiedByMe면 내 세션으로 복귀시킨다.
export async function getRobots(teamId: number): Promise<RobotSummaryResponse[]> {
  const res = await apiFetch<{ items: RobotSummaryResponse[] }>(
    `/api/v1/robots?teamId=${teamId}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '로봇 목록을 불러오지 못했습니다.');
  }

  return res.data.items;
}

// 4.3 — 등록은 OWNER·MANAGER 전용. robotUid는 서버가 자동 채번한다(robot-NNN),
// 사람이 입력하게 하면 오타·중복으로 MQTT 토픽이 충돌할 수 있어서다.
// deviceId는 실제 라즈베리파이/젯슨에 심어둔 엣지 장치 ID와 정확히 일치해야
// 그 장치가 부팅 시 이 로봇으로 인식된다 — 안 맞으면 실제 로봇과 연결되지 않는다.
export interface RobotCreatedResponse {
  id: number;
  robotUid: string;
  name: string;
  deviceId: string | null;
}

export async function createRobot(
  teamId: number,
  name: string,
  deviceId: string
): Promise<RobotCreatedResponse> {
  const res = await apiFetch<RobotCreatedResponse>('/api/v1/robots', {
    method: 'POST',
    body: JSON.stringify({ teamId, name, deviceId }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '로봇 추가에 실패했습니다.');
  }

  return res.data;
}

// 4.5 — 삭제는 OWNER 전용, 소프트 삭제(deleted_at)라 기존 감지 데이터는 남는다.
// 조종 중인 로봇을 지우려 하면 409 CONTROL_OCCUPIED가 온다.
export async function deleteRobot(robotUid: string): Promise<void> {
  const res = await apiFetch<null>(`/api/v1/robots/${robotUid}`, { method: 'DELETE' });

  if (!res.success) {
    throw new Error(res.error?.message ?? '로봇 삭제에 실패했습니다.');
  }
}

// 4.2 — 로봇 관리 페이지의 정보 패널용. 목록(4.1)에 없는 heading·todayDetectionCount가 있다.
export interface RobotDetailResponse {
  id: number;
  robotUid: string;
  name: string;
  teamId: number;
  teamName: string;
  batteryLevel: number | null;
  lat: number | null;
  lng: number | null;
  heading: number | null;
  lastSeenAt: string | null;
  occupiedBy: string | null;
  occupiedByMe: boolean;
  todayDetectionCount: number;
  createdAt: string;
}

export async function getRobotDetail(robotUid: string): Promise<RobotDetailResponse> {
  const res = await apiFetch<RobotDetailResponse>(`/api/v1/robots/${robotUid}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '로봇 정보를 불러오지 못했습니다.');
  }

  return res.data;
}

// 4.6.1 — 로봇 한 대에 컴퓨팅 유닛이 둘이다(PI 주행·영상 / JETSON AI 감지).
// lastSeenAt은 장치별 마지막 토큰 발급 시각 — null이면 한 번도 붙은 적이 없다(설치 전).
export type RobotDeviceType = 'PI' | 'JETSON';

export interface RobotDeviceResponse {
  deviceType: RobotDeviceType;
  identity: string;
  lastSeenAt: string | null;
  createdAt: string;
}

export async function getRobotDevices(robotUid: string): Promise<RobotDeviceResponse[]> {
  const res = await apiFetch<{ items: RobotDeviceResponse[] }>(`/api/v1/robots/${robotUid}/devices`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '장치 정보를 불러오지 못했습니다.');
  }

  return res.data.items;
}

// 4.7 — 영상 시청 세션. 라파는 평소 LiveKit에 붙어있지 않고 첫 시청자가 붙을 때 서버가
// MQTT로 깨우므로, 토큰을 받았다고 영상이 바로 나온다고 가정하면 안 된다(★ 프론트 필수 규칙).
export interface StreamSessionResponse {
  token: string;
  wsUrl: string;
  room: string;
  identity: string;
  canControl: boolean;
  viewerCount: number;
  expiresAt: string;
}

async function requestStreamSession(robotUid: string, path: string): Promise<StreamSessionResponse> {
  const res = await apiFetch<StreamSessionResponse>(
    `/api/v1/robots/${robotUid}/stream-sessions${path}`,
    { method: 'POST' }
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '영상 세션을 시작하지 못했습니다.');
  }

  return res.data;
}

export function startStreamSession(robotUid: string): Promise<StreamSessionResponse> {
  return requestStreamSession(robotUid, '');
}

// 30초 권장 주기로 호출한다 — keepalive 주기와 토큰 TTL은 다른 값이라, 갱신을 멈추면
// 60초 뒤 좀비 정리 스케줄러가 세션을 TIMEOUT으로 정리한다.
export function keepaliveStreamSession(robotUid: string): Promise<StreamSessionResponse> {
  return requestStreamSession(robotUid, '/keepalive');
}

// 멱등이다 — 이미 끝난 세션에 다시 불러도 200이다. 탭을 닫을 때 반드시 보낸다(★ 규칙 3).
export async function endStreamSession(robotUid: string): Promise<void> {
  const res = await apiFetch<null>(`/api/v1/robots/${robotUid}/stream-sessions`, {
    method: 'DELETE',
  });

  if (!res.success) {
    throw new Error(res.error?.message ?? '영상 세션 종료에 실패했습니다.');
  }
}

// ── Gold 연동 — FRONTEND_HANDOFF_20260805.md 3장 ─────────────────────────────
// 경로는 robotUid로 맞다(문서 0장 #1 — 변환은 서버가 함). 날짜는 이 7개 전부
// KST 날짜 문자열("YYYY-MM-DD", 양끝 포함)이다 — telemetry만 예외(UTC 시각, 24h
// 이하, 반열림). 모든 응답에 snapshot 봉투가 붙는다(문서 1장) — snapshot이
// null이면 "그 팀 로봇의 Gold 스냅샷을 한 번도 못 받음"(연동 전)이지 에러가
// 아니다.

export type MotionState = 'STOPPED' | 'MOVING' | 'TURNING' | 'UNKNOWN';
export type SensorStatus = 'NORMAL' | 'WARNING' | 'CRITICAL' | 'UNKNOWN';
export type FaultSeverity = 'INFO' | 'WARNING' | 'ERROR' | 'CRITICAL';

export interface RobotGoldSnapshot {
  goldRunId: string;
  generatedAt: string;
  activatedAt: string;
}

// robot_latest_status + robot_operation_status 병합. 목록은 팀의 로봇 전부라(문서
// 3.2) robotUid·deviceId·name을 뺀 전 필드가 nullable — 스냅샷에 없는 로봇도
// 그 세 값만 채워진 행으로 온다. openFaultCount: null은 0이 아니라 "모름"이다.
export interface RobotStatusResponse {
  robotUid: string;
  deviceId: string;
  name: string;
  lastSeenAt: string | null;
  latitude: number | null;
  longitude: number | null;
  speedMps: number | null;
  motionState: MotionState | null;
  batteryPercent: number | null;
  temperatureC: number | null;
  humidityPercent: number | null;
  cpuTemperatureC: number | null;
  signalStrengthDbm: number | null;
  sensorStatus: SensorStatus | null;
  lastEventAt: string | null;
  lastEventType: string | null;
  onMission: boolean | null;
  currentMissionId: string | null;
  currentMissionType: string | null;
  currentMissionStartedAt: string | null;
  charging: boolean | null;
  chargingStartedAt: string | null;
  openFaultCount: number | null;
  latestOpenFaultCode: string | null;
  latestOpenFaultSeverity: FaultSeverity | null;
  latestOpenFaultRaisedAt: string | null;
}

export interface RobotStatusesResponse {
  snapshot: RobotGoldSnapshot | null;
  items: RobotStatusResponse[];
}

export async function getRobotStatuses(teamId: number): Promise<RobotStatusesResponse> {
  const res = await apiFetch<RobotStatusesResponse>(`/api/v1/robots/status?teamId=${teamId}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '로봇 운영 현황을 불러오지 못했습니다.');
  }

  return res.data;
}

// robot_daily_activity + robot_daily_operations — **하루 한 행씩, 기간 내 날짜 수만큼
// 온다** (실제 백엔드 DTO `RobotDailyActivityRow` 확인 완료 — 단일 합계 객체가 아니다).
// ★★ missionSuccessRate·commandSuccessRate를 프론트에서 다시 계산하지 말 것 —
// missionCompletedCount / missionStartedCount로 계산하면 밤을 넘긴 진행 중 임무가
// 실패로 잡힌다. null은 0%가 아니라 "그 날 끝난 임무/명령이 없음"이다.
// 여러 날을 하나로 합칠 때도 같은 원칙 — rate의 평균이 아니라 count 합으로 재계산한다
// (aggregateDailyActivity 참고). 가동 시간은 firstSampleAt~lastSampleAt으로 화면에서
// 직접 계산한다(서버가 정의를 하나로 못 정해서 원본만 준다).
export interface RobotDailyActivityRow {
  date: string; // KST 발생일
  missionStartedCount: number;
  missionCompletedCount: number;
  missionFailedCount: number;
  commandSentCount: number;
  commandAckedCount: number;
  commandFailedCount: number;
  averageCommandLatencyMs: number | null;
  chargingSessionCount: number;
  chargingDurationMinutes: number | null;
  completedMissionDistanceM: number | null;
  faultRaisedCount: number;
  faultClearedCount: number;
  criticalFaultCount: number;
  emergencyStopCount: number;
  missionSuccessRate: number | null;
  commandSuccessRate: number | null;
  sampleCount: number | null;
  firstSampleAt: string | null;
  lastSampleAt: string | null;
  odometerDeltaM: number | null;
  averageSpeedMps: number | null;
  maximumSpeedMps: number | null;
  minimumBatteryPercent: number | null;
  maximumCpuTemperatureC: number | null;
}

export interface RobotDailyActivityResponse {
  snapshot: RobotGoldSnapshot | null;
  items: RobotDailyActivityRow[];
}

// from/to는 KST 날짜 문자열("YYYY-MM-DD")이어야 한다 — ISO 인스턴트를 보내면 400.
export async function getRobotDailyActivity(
  robotUid: string,
  query: { from: string; to: string }
): Promise<RobotDailyActivityResponse> {
  const params = new URLSearchParams({ from: query.from, to: query.to });
  const res = await apiFetch<RobotDailyActivityResponse>(
    `/api/v1/robots/${robotUid}/daily-activity?${params.toString()}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '운영 KPI를 불러오지 못했습니다.');
  }

  return res.data;
}

export interface RobotDailyActivityAggregate {
  missionStartedCount: number;
  missionCompletedCount: number;
  missionFailedCount: number;
  missionSuccessRate: number | null;
  commandSentCount: number;
  commandAckedCount: number;
  commandFailedCount: number;
  commandSuccessRate: number | null;
  chargingSessionCount: number;
  chargingDurationMinutes: number;
  faultRaisedCount: number;
  faultClearedCount: number;
  firstSampleAt: string | null;
  lastSampleAt: string | null;
}

// 여러 날짜 행을 화면 KPI 하나로 합친다. 비율은 하루치 rate를 평균 내지 않고
// count를 먼저 합산한 뒤 다시 나눈다 — Gold 신뢰도 SUM/COUNT 재집계와 같은 원칙
// (하루 1건짜리와 20건짜리 성공률이 같은 무게로 들어가면 틀린다).
export function aggregateDailyActivity(items: RobotDailyActivityRow[]): RobotDailyActivityAggregate {
  const acc: RobotDailyActivityAggregate = {
    missionStartedCount: 0,
    missionCompletedCount: 0,
    missionFailedCount: 0,
    missionSuccessRate: null,
    commandSentCount: 0,
    commandAckedCount: 0,
    commandFailedCount: 0,
    commandSuccessRate: null,
    chargingSessionCount: 0,
    chargingDurationMinutes: 0,
    faultRaisedCount: 0,
    faultClearedCount: 0,
    firstSampleAt: null,
    lastSampleAt: null,
  };

  for (const item of items) {
    acc.missionStartedCount += item.missionStartedCount;
    acc.missionCompletedCount += item.missionCompletedCount;
    acc.missionFailedCount += item.missionFailedCount;
    acc.commandSentCount += item.commandSentCount;
    acc.commandAckedCount += item.commandAckedCount;
    acc.commandFailedCount += item.commandFailedCount;
    acc.chargingSessionCount += item.chargingSessionCount;
    acc.chargingDurationMinutes += item.chargingDurationMinutes ?? 0;
    acc.faultRaisedCount += item.faultRaisedCount;
    acc.faultClearedCount += item.faultClearedCount;

    if (item.firstSampleAt && (!acc.firstSampleAt || item.firstSampleAt < acc.firstSampleAt)) {
      acc.firstSampleAt = item.firstSampleAt;
    }
    if (item.lastSampleAt && (!acc.lastSampleAt || item.lastSampleAt > acc.lastSampleAt)) {
      acc.lastSampleAt = item.lastSampleAt;
    }
  }

  const missionDenom = acc.missionCompletedCount + acc.missionFailedCount;
  acc.missionSuccessRate = missionDenom > 0 ? acc.missionCompletedCount / missionDenom : null;

  const commandDenom = acc.commandAckedCount + acc.commandFailedCount;
  acc.commandSuccessRate = commandDenom > 0 ? acc.commandAckedCount / commandDenom : null;

  return acc;
}

export type MissionStatus = 'MISSION_COMPLETED' | 'MISSION_FAILED';

// 종료된 임무만 온다 — 진행 중 임무는 여기 없고 getRobotStatuses().currentMissionId
// 쪽에 있다(문서 3.5). failureCode 어휘는 늘어날 수 있어 문자열로만 좁힌다.
export interface RobotMissionItem {
  missionId: string;
  missionStartedAt: string;
  missionEndedAt: string;
  missionStatus: MissionStatus;
  missionType: string | null;
  routeId: string | null;
  plannedDistanceM: number | null;
  actualDistanceM: number | null;
  durationSeconds: number | null;
  failureCode: string | null;
}

// 페이징 봉투 — API_SPEC 0.1의 "페이징 있는 목록"과 같은 모양에 snapshot만 더 붙는다.
export interface RobotMissionsResponse {
  snapshot: RobotGoldSnapshot | null;
  items: RobotMissionItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
}

export interface GetRobotMissionsQuery {
  status?: MissionStatus;
  page?: number;
  size?: number; // 최대 100
}

export async function getRobotMissions(
  robotUid: string,
  query: GetRobotMissionsQuery = {}
): Promise<RobotMissionsResponse> {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  params.set('page', String(query.page ?? 0));
  params.set('size', String(query.size ?? 20));

  const res = await apiFetch<RobotMissionsResponse>(
    `/api/v1/robots/${robotUid}/missions?${params.toString()}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '임무 이력을 불러오지 못했습니다.');
  }

  return res.data;
}

// 미해제(open: true)가 맨 위로 정렬돼서 온다. 재발한 장애는 faultId가 새로
// 발급되므로 재발 횟수를 세려면 faultCode로 묶어야 한다(문서 3.6).
export interface RobotFaultItem {
  faultId: string;
  raisedAt: string;
  clearedAt: string | null;
  open: boolean;
  durationMinutes: number | null;
  severity: FaultSeverity;
  faultCode: string | null;
  faultComponent: string | null;
  faultMessage: string | null;
  missionId: string | null;
}

export interface RobotFaultsResponse {
  snapshot: RobotGoldSnapshot | null;
  items: RobotFaultItem[];
}

export interface GetRobotFaultsQuery {
  openOnly?: boolean;
}

export async function getRobotFaults(
  robotUid: string,
  query: GetRobotFaultsQuery = {}
): Promise<RobotFaultsResponse> {
  const params = new URLSearchParams();
  if (query.openOnly) params.set('openOnly', 'true');

  const res = await apiFetch<RobotFaultsResponse>(
    `/api/v1/robots/${robotUid}/faults?${params.toString()}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '장애 이력을 불러오지 못했습니다.');
  }

  return res.data;
}

// 🟢 아직 미구현 — 붙일 때 참고 (문서 3.7):
// GET /api/v1/robots/{robotUid}/telemetry?from=2026-08-03T00:00:00Z&to=2026-08-04T00:00:00Z
// UTC 시각, 반열림([from, to)), 최대 24시간(초과 시 자르지 않고 400). 1분 버킷이라
// 24시간이면 최대 1440행 — 기간 선택 UI에 상한을 걸어야 한다.
