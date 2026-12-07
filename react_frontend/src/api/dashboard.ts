import { apiFetch } from './client';

// API_SPEC 5.11. 대시보드 상단 지표 3종을 한 번에 받는다(개별 API 호출 방지).
// onlineCount는 v0.14에서 제거됐다 — 채울 경로(MQTT status 구독)가 없어 로봇 status와
// 함께 빠졌다. 로봇 생존은 로봇 관리 화면에서 개별 lastSeenAt으로 본다.
export interface DashboardSummaryResponse {
  totalRobotCount: number;
  todayDetectionCount: number;
  // 지금까지 이 팀이 관측한 종 수(전체 기간, DashboardResponse.speciesCount) — Home의
  // "관측 종 수" KPI는 이 값을 그대로 쓴다. 최근 N일로 스코프된 값이 아니다.
  speciesCount: number;
  individualCount: number;
  unassignedCount: number;
}

// 백엔드 구현 순서상 아직 컨트롤러가 없다(404 예상). 호출부는 실패를 페이지 에러로
// 올리지 않고 해당 섹션만 빈 상태로 흘려보낸다.
export async function getDashboardSummary(
  teamId: number
): Promise<DashboardSummaryResponse> {
  const res = await apiFetch<DashboardSummaryResponse>(
    `/api/v1/dashboard?teamId=${teamId}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '대시보드 요약을 불러오지 못했습니다.');
  }

  return res.data;
}
