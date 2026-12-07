import { apiFetch } from './client';

// API_SPEC 6장 — 2차 기능. Core AI가 개체 ID를 아직 안 줘서 1차에서는 목록이 항상 빈 배열이다.
// status는 CONFIRMED/UNCONFIRMED만 온다 — MERGED는 목록에서 항상 제외된다(6.1).
export type IndividualStatus = 'CONFIRMED' | 'UNCONFIRMED';

export interface IndividualResponse {
  id: number;
  species: string;
  label: string;
  nickname: string | null;
  status: IndividualStatus;
  seenCount: number;
  firstSeenAt: string;
  lastSeenAt: string;
}

interface IndividualPageResponse {
  items: IndividualResponse[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
}

export interface GetIndividualsQuery {
  teamId: number;
  species?: string;
  q?: string;
  status?: IndividualStatus;
  page?: number;
  size?: number;
}

export async function getIndividuals(query: GetIndividualsQuery): Promise<IndividualPageResponse> {
  const params = new URLSearchParams({ teamId: String(query.teamId) });
  if (query.species) params.set('species', query.species);
  if (query.q) params.set('q', query.q);
  if (query.status) params.set('status', query.status);
  if (query.page !== undefined) params.set('page', String(query.page));
  if (query.size !== undefined) params.set('size', String(query.size));

  const res = await apiFetch<IndividualPageResponse>(`/api/v1/individuals?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '개체 목록을 불러오지 못했습니다.');
  }

  return res.data;
}

// API_SPEC 6.3 — label은 바꿀 수 없다. nickname만 수정.
export async function updateIndividualNickname(
  individualId: number,
  nickname: string
): Promise<IndividualResponse> {
  const res = await apiFetch<IndividualResponse>(`/api/v1/individuals/${individualId}`, {
    method: 'PATCH',
    body: JSON.stringify({ nickname }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '닉네임 수정에 실패했습니다.');
  }

  return res.data;
}

// API_SPEC 6.3 — nickname과 같은 PATCH, 보낸 필드만 바뀐다. 미확정 개체를 사람이 확정할 때 쓴다.
export async function setIndividualStatus(
  individualId: number,
  status: IndividualStatus
): Promise<IndividualResponse> {
  const res = await apiFetch<IndividualResponse>(`/api/v1/individuals/${individualId}`, {
    method: 'PATCH',
    body: JSON.stringify({ status }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '개체 상태 변경에 실패했습니다.');
  }

  return res.data;
}

// API_SPEC 6.2 — Core AI가 아직 individualId를 안 줘서(2차 기능), 개체는 이 API로
// 연구자가 감지 하나를 골라 수동으로 만드는 것이 유일한 등록 경로다. label은 서버가
// 자동 채번한다(deer_3 등). detectionId를 주면 그 감지를 곧바로 이 개체에 연결한다.
export interface CreateIndividualParams {
  teamId: number;
  species: string;
  nickname?: string;
  detectionId?: number;
}

export interface CreatedIndividualResponse {
  id: number;
  species: string;
  label: string;
  nickname: string | null;
  seenCount: number;
}

export async function createIndividual(
  params: CreateIndividualParams
): Promise<CreatedIndividualResponse> {
  const res = await apiFetch<CreatedIndividualResponse>('/api/v1/individuals', {
    method: 'POST',
    body: JSON.stringify(params),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '개체 등록에 실패했습니다.');
  }

  return res.data;
}

// API_SPEC 6.5 — individualId의 감지를 전부 targetIndividualId로 옮기고 원본은 MERGED로 남긴다
// (삭제 아님). 셋 이상을 한 번에 합치는 API는 없어서, 대상 하나를 정하고 나머지를 하나씩 부른다.
export interface MergeIndividualResponse {
  mergedFrom: number;
  mergedInto: number;
  movedDetectionCount: number;
}

export async function mergeIndividual(
  individualId: number,
  targetIndividualId: number
): Promise<MergeIndividualResponse> {
  const res = await apiFetch<MergeIndividualResponse>(`/api/v1/individuals/${individualId}/merge`, {
    method: 'POST',
    body: JSON.stringify({ targetIndividualId }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '개체 병합에 실패했습니다.');
  }

  return res.data;
}
