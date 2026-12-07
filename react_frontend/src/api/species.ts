import { apiFetch } from './client';

// API_SPEC 5.1, 0.8. 종 마스터는 앱에서 한 번만 받아 캐시한다 — 개별 감지 응답에는
// species 코드(예: water_deer)만 오고, 표시용 한글 이름·학명·색은 이 마스터에서 찾아 붙인다.
export interface SpeciesResponse {
  species: string;
  nameKo: string;
  nameEn: string | null;
  scientificName: string | null;
  colorHex: string | null;
  count: number | null;
}

export interface GetSpeciesQuery {
  teamId?: number;
  observedOnly?: boolean;
}

// 인자 없이 부르면 observedOnly=false(기본)로 전체 마스터를 받는다 — 팀과 무관한 캐시라
// 팀 선택 전에도 미리 받아둘 수 있다. observedOnly=true(teamId 필수)면 그 팀이 실제로
// 관측한 종만 count와 함께 온다 — 통계 페이지의 종 필터처럼 "본 적 있는 종"만 보여줄 때 쓴다.
export async function getSpecies(query: GetSpeciesQuery = {}): Promise<SpeciesResponse[]> {
  const params = new URLSearchParams();
  if (query.teamId !== undefined) params.set('teamId', String(query.teamId));
  if (query.observedOnly) params.set('observedOnly', 'true');
  const qs = params.toString();

  const res = await apiFetch<{ items: SpeciesResponse[] }>(`/api/v1/species${qs ? `?${qs}` : ''}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '종 정보를 불러오지 못했습니다.');
  }

  return res.data.items;
}

// error.code까지 필요한 호출부(종 추가 시 DUPLICATE_SPECIES_CODE를 보고 PUT으로 넘어가는 곳)를 위해
// message만 담는 Error 대신 code를 함께 들고 다닌다.
export class SpeciesApiError extends Error {
  code: string;

  constructor(code: string, message: string) {
    super(message);
    this.code = code;
  }
}

// 종 마스터 신규 등록. 마스터에 아예 없는 코드일 때만 쓸 수 있다 — 이미 있으면(대개 검수
// 정정이나 Core AI 수신이 label_ko=code로 자동 등록해둔 상태) 409 DUPLICATE_SPECIES_CODE라
// updateSpeciesName(PUT)으로 넘어가야 한다.
export async function createSpecies(payload: { code: string; nameKo: string }): Promise<SpeciesResponse> {
  const res = await apiFetch<SpeciesResponse>('/api/v1/species', {
    method: 'POST',
    body: JSON.stringify(payload),
  });

  if (!res.success || !res.data) {
    throw new SpeciesApiError(res.error?.code ?? 'UNKNOWN', res.error?.message ?? '종을 추가하지 못했습니다.');
  }

  return res.data;
}

// 이미 마스터에 있는 종(자동 등록으로 label_ko가 코드값 그대로인 경우 포함)의 한글 이름을 채운다/고친다.
export async function updateSpeciesName(code: string, nameKo: string): Promise<SpeciesResponse> {
  const res = await apiFetch<SpeciesResponse>(`/api/v1/species/${encodeURIComponent(code)}`, {
    method: 'PUT',
    body: JSON.stringify({ nameKo }),
  });

  if (!res.success || !res.data) {
    throw new SpeciesApiError(
      res.error?.code ?? 'UNKNOWN',
      res.error?.message ?? '한글 이름을 저장하지 못했습니다.'
    );
  }

  return res.data;
}
