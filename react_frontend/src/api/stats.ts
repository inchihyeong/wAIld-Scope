import { apiFetch } from './client';
import { toKstDateOnly } from '../utils/period';

export interface StatsQuery {
  from?: string;
  to?: string;
  tz?: string;
}

function buildQuery(teamId: number, query: StatsQuery): URLSearchParams {
  const params = new URLSearchParams({ teamId: String(teamId) });
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.tz) params.set('tz', query.tz);
  return params;
}

// API_SPEC 5.5 — 카드 4종 + 스파크라인을 한 번에 받는다. 오탐은 기본 제외, 정정된 종 기준
// 집계다(0.6·0.7). detectionCountDelta·topSpecies는 데이터가 없으면 null.
//
// FRONTEND_HANDOFF_20260805.md 6장 — detectionCount는 트랙(원본 행) 수가 아니라
// encounter 기준 "관측 수"다. trackCount(원본 행 수, COUNT(*))는 화면에서 안 쓰지만
// API가 그대로 내려주는 필드라 남겨 둔다.
export interface StatsSummaryResponse {
  detectionCount: number;
  trackCount: number;
  detectionCountDelta: number | null;
  avgConfidence: number;
  speciesCount: number;
  topSpecies: { species: string; count: number; ratio: number } | null;
  verifiedRatio: number;
  verifiedCount: number;
  tz: string;
  trend: { date: string; count: number }[];
}

export interface StatsSummaryQuery extends StatsQuery {
  species?: string;
}

export async function getStatsSummary(
  teamId: number,
  query: StatsSummaryQuery = {}
): Promise<StatsSummaryResponse> {
  const params = buildQuery(teamId, query);
  if (query.species) params.set('species', query.species);

  const res = await apiFetch<StatsSummaryResponse>(`/api/v1/stats/summary?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '통계 요약을 불러오지 못했습니다.');
  }

  return res.data;
}

// API_SPEC 5.6 — items는 항상 24개 고정(빈 시간대도 count:0으로 채워져 온다).
// compareCount는 compare=true일 때만 필드 자체가 존재한다.
export interface StatsHourlyItem {
  hour: number;
  count: number;
  compareCount?: number;
}

export interface StatsHourlyResponse {
  tz: string;
  items: StatsHourlyItem[];
}

export interface StatsHourlyQuery extends StatsQuery {
  compare?: boolean;
  species?: string;
}

export async function getStatsHourly(
  teamId: number,
  query: StatsHourlyQuery = {}
): Promise<StatsHourlyResponse> {
  const params = buildQuery(teamId, query);
  if (query.compare) params.set('compare', 'true');
  if (query.species) params.set('species', query.species);

  const res = await apiFetch<StatsHourlyResponse>(`/api/v1/stats/hourly?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '시간대별 통계를 불러오지 못했습니다.');
  }

  return res.data;
}

// API_SPEC 5.7 — count 내림차순은 서버가 정렬해서 준다. speciesCount·topSpecies는
// summary(5.5)와 같은 쿼리에서 나오는 값이라 항상 일치해야 한다.
export interface StatsSpeciesItem {
  species: string;
  count: number;
}

export interface StatsSpeciesResponse {
  items: StatsSpeciesItem[];
  total: number;
  speciesCount: number;
}

export async function getStatsSpecies(
  teamId: number,
  query: StatsQuery = {}
): Promise<StatsSpeciesResponse> {
  const res = await apiFetch<StatsSpeciesResponse>(
    `/api/v1/stats/species?${buildQuery(teamId, query).toString()}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '종별 분포를 불러오지 못했습니다.');
  }

  return res.data;
}

// FRONTEND_HANDOFF_20260805.md 1·3.1장 — Gold `daily_species_metrics` 기반 종별 요약.
// 모든 Gold 응답 공통 봉투: snapshot이 null이면 "스냅샷을 한 번도 못 받음"(연동 전),
// 아니면 스냅샷 생성 시각을 화면에 노출해야 한다("데이터 기준: ...").
export interface GoldSnapshot {
  goldRunId: string;
  generatedAt: string;
  activatedAt: string;
}

export type SpeciesSummaryGroupBy = 'species' | 'date' | 'device';

// groupBy로 고르지 않은 축은 null로 온다(기간 전체를 합친 값이라 특정 값을 못
// 가리켜서). 기본값(groupBy 생략)이 'species'라, 화면에서 groupBy를 안 보내면
// 종 하나당 행 하나가 그대로 온다 — 클라이언트에서 다시 합칠 필요가 없다.
export interface SpeciesSummaryItem {
  date: string | null;
  species: string | null;
  deviceId: string | null;
  robotUid: string | null;
  observationCount: number;
  averageSpeciesConfidence: number | null;
  averageIdentitySimilarity: number | null;
  matchedCount: number;
  newCount: number;
  uncertainCount: number;
}

export interface SpeciesSummaryResponse {
  snapshot: GoldSnapshot | null;
  items: SpeciesSummaryItem[];
}

export interface SpeciesSummaryQuery {
  from?: string; // ISO 인스턴트로 넘기면 KST 날짜로 변환해서 보낸다(YYYY-MM-DD, 양끝 포함)
  to?: string;
  groupBy?: SpeciesSummaryGroupBy;
  species?: string;
  robotUid?: string;
}

export async function getSpeciesSummary(
  teamId: number,
  query: SpeciesSummaryQuery = {}
): Promise<SpeciesSummaryResponse> {
  const params = new URLSearchParams({ teamId: String(teamId) });
  if (query.from) params.set('from', toKstDateOnly(query.from));
  if (query.to) params.set('to', toKstDateOnly(query.to));
  if (query.groupBy) params.set('groupBy', query.groupBy);
  if (query.species) params.set('species', query.species);
  if (query.robotUid) params.set('robotUid', query.robotUid);

  const res = await apiFetch<SpeciesSummaryResponse>(
    `/api/v1/stats/species-summary?${params.toString()}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '종별 상세 지표를 불러오지 못했습니다.');
  }

  return res.data;
}
