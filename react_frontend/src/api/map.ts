import { apiFetch } from './client';

export interface MapBounds {
  minLat: number;
  maxLat: number;
  minLng: number;
  maxLng: number;
}

export interface MapQuery extends MapBounds {
  teamId: number;
  from?: string;
  to?: string;
  species?: string;
}

function boundsParams(query: MapBounds & { teamId: number }): URLSearchParams {
  return new URLSearchParams({
    teamId: String(query.teamId),
    minLat: String(query.minLat),
    maxLat: String(query.maxLat),
    minLng: String(query.minLng),
    maxLng: String(query.maxLng),
  });
}

// API_SPEC 5.8 — 마커 최소 필드만 온다(이미지·speciesLabel 없음, 0.8). 팝업을 열 때는
// GET /detections/{id}(5.3)로 상세를 따로 받는다. limit 기본 500·최대 2000.
export interface MapMarkerItem {
  id: number;
  species: string;
  lat: number;
  lng: number;
  detectedAt: string;
}

export interface MapMarkersResponse {
  items: MapMarkerItem[];
  truncated: boolean;
}

export async function getDetectionMarkers(
  query: MapQuery & { limit?: number }
): Promise<MapMarkersResponse> {
  const params = boundsParams(query);
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.species) params.set('species', query.species);
  if (query.limit !== undefined) params.set('limit', String(query.limit));

  const res = await apiFetch<MapMarkersResponse>(`/api/v1/detections/map?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '지도 마커를 불러오지 못했습니다.');
  }

  return res.data;
}

// API_SPEC 5.9 — 마커(5.8)와 같은 WHERE를 공유한다(한쪽만 필터링하면 두 모드가 다른 데이터를
// 보여준다). precision은 반올림 소수 자릿수(기본 4 ≈ 11m, 상한 6) — 값이 클수록 격자가 잘게 쪼개진다.
export interface HeatmapCell {
  lat: number;
  lng: number;
  count: number;
}

export interface HeatmapResponse {
  cells: HeatmapCell[];
  maxCount: number;
}

export async function getDetectionHeatmap(
  query: MapQuery & { precision?: number }
): Promise<HeatmapResponse> {
  const params = boundsParams(query);
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.species) params.set('species', query.species);
  if (query.precision !== undefined) params.set('precision', String(query.precision));

  const res = await apiFetch<HeatmapResponse>(`/api/v1/detections/heatmap?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '히트맵 데이터를 불러오지 못했습니다.');
  }

  return res.data;
}
