import { apiFetch, apiDownload } from './client';

// API_SPEC 0.10 — 검수 상태.
export type VerificationStatus = 'UNVERIFIED' | 'VERIFIED' | 'CORRECTED' | 'FALSE_POSITIVE';

// API_SPEC 5.2. species는 코드만 온다 — 표시용 이름은 종 마스터(api/species.ts)에서 찾는다(0.8).
// imageUrl은 presigned URL이라 유효 시간이 있다(기본 15분) — 저장해 재사용하지 말 것.
export interface DetectionSummaryResponse {
  id: number;
  robotUid: string;
  robotName: string;
  species: string;
  originalSpecies: string | null;
  confidence: number;
  verificationStatus: VerificationStatus;
  lat: number;
  lng: number;
  temperature: number | null;
  humidity: number | null;
  imageUrl: string;
  individualId: number | null;
  individualLabel: string | null;
  detectedAt: string;
}

// 감지 목록만 페이징 봉투(0.1)를 쓴다. 두 번째 페이징 API가 생기면 client.ts로 올린다.
export interface DetectionPageResponse {
  items: DetectionSummaryResponse[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
}

// 대시보드는 최신 몇 건만 필요해서 size만 넘기고 페이지 메타는 버린다.
// 기본 정렬이 detectedAt desc(5.2)라 page 없이 size만 줘도 "최근 N건"이 된다.
export async function getRecentDetections(
  teamId: number,
  size: number
): Promise<DetectionSummaryResponse[]> {
  const res = await apiFetch<DetectionPageResponse>(
    `/api/v1/detections?teamId=${teamId}&size=${size}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '최근 감지 내역을 불러오지 못했습니다.');
  }

  return res.data.items;
}

// 전체 탐지 피드(개요 "전체 피드 보기") — 종·로봇·검수 상태로 걸러가며 페이지네이션으로 넘긴다.
// verificationStatus에 FALSE_POSITIVE를 넣을 땐 includeFalsePositive도 true로 같이 보내야
// 한다 — 서버가 기본으로 오탐을 무조건 빼기 때문이다(5.2, DetectionMapper searchWhere).
export interface GetDetectionsQuery {
  teamId: number;
  species?: string;
  robotUid?: string;
  verificationStatus?: VerificationStatus;
  includeFalsePositive?: boolean;
  from?: string;
  to?: string;
  page?: number;
  size?: number;
}

export async function getDetections(query: GetDetectionsQuery): Promise<DetectionPageResponse> {
  const params = new URLSearchParams({ teamId: String(query.teamId) });
  if (query.species) params.set('species', query.species);
  if (query.robotUid) params.set('robotUid', query.robotUid);
  if (query.verificationStatus) params.set('verificationStatus', query.verificationStatus);
  if (query.includeFalsePositive) params.set('includeFalsePositive', 'true');
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.page !== undefined) params.set('page', String(query.page));
  if (query.size !== undefined) params.set('size', String(query.size));

  const res = await apiFetch<DetectionPageResponse>(`/api/v1/detections?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '탐지 목록을 불러오지 못했습니다.');
  }

  return res.data;
}

// 통계 페이지의 파생 지표(검수 현황·로봇별 비교·신뢰도 구간)용 — 전용 집계 API가 없어서
// 필터만 바꿔가며 size=1로 불러오고 totalElements만 읽는다. 필터 조합이 늘수록 호출도 늘어난다.
export interface DetectionCountQuery {
  teamId: number;
  from?: string;
  to?: string;
  robotUid?: string;
  species?: string;
  verificationStatus?: VerificationStatus;
  minConfidence?: number;
  maxConfidence?: number;
  includeFalsePositive?: boolean;
}

export async function getDetectionCount(query: DetectionCountQuery): Promise<number> {
  const params = new URLSearchParams({ teamId: String(query.teamId), size: '1' });
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.robotUid) params.set('robotUid', query.robotUid);
  if (query.species) params.set('species', query.species);
  if (query.verificationStatus) params.set('verificationStatus', query.verificationStatus);
  if (query.minConfidence !== undefined) params.set('minConfidence', String(query.minConfidence));
  if (query.maxConfidence !== undefined) params.set('maxConfidence', String(query.maxConfidence));
  if (query.includeFalsePositive) params.set('includeFalsePositive', 'true');

  const res = await apiFetch<DetectionPageResponse>(`/api/v1/detections?${params.toString()}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '감지 건수를 불러오지 못했습니다.');
  }

  return res.data.totalElements;
}

// API_SPEC 5.3. 목록보다 필드가 많다(검수자, 관측 시간, 이미지 원본 크기, 개체 닉네임 등) —
// 목록 클릭 시 상세 팝업용으로 한 번 더 부른다.
export interface DetectionDetailResponse {
  id: number;
  robotUid: string;
  robotName: string;
  species: string;
  originalSpecies: string | null;
  confidence: number;
  detectionConfidence: number | null;
  verificationStatus: VerificationStatus;
  verifiedBy: { id: number; name: string } | null;
  verifiedAt: string | null;
  lat: number;
  lng: number;
  temperature: number | null;
  humidity: number | null;
  imageUrl: string;
  imageWidth: number | null;
  imageHeight: number | null;
  durationMs: number | null;
  individual: { id: number; label: string; nickname: string | null } | null;
  detectedAt: string;
  createdAt: string;
}

export async function getDetectionDetail(detectionId: number): Promise<DetectionDetailResponse> {
  const res = await apiFetch<DetectionDetailResponse>(`/api/v1/detections/${detectionId}`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '탐지 상세 정보를 불러오지 못했습니다.');
  }

  return res.data;
}

// API_SPEC 5.4 — 검수. species는 status=CORRECTED일 때만 보낸다(그 외엔 서버가 400).
// 권한은 팀원 전원 — 검수가 연구자 본업이라 관리자로 묶으면 병목이 된다.
export interface VerifyDetectionRequest {
  status: VerificationStatus;
  species?: string;
}

export interface VerifyDetectionResponse {
  id: number;
  verificationStatus: VerificationStatus;
  species: string;
  originalSpecies: string;
  verifiedBy: { id: number; name: string } | null;
  verifiedAt: string | null;
  // 정정한 종이 마스터에 없어서 이번에 자동 등록됐는지 — true면 종 마스터 캐시를
  // 다시 받아야 새 종이 이름·색과 함께 보인다(캐시 무효화, FE 리뷰 지적 11번).
  speciesCreated: boolean;
}

export async function verifyDetection(
  detectionId: number,
  request: VerifyDetectionRequest
): Promise<VerifyDetectionResponse> {
  const res = await apiFetch<VerifyDetectionResponse>(
    `/api/v1/detections/${detectionId}/verification`,
    {
      method: 'PATCH',
      body: JSON.stringify(request),
    }
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '검수 처리에 실패했습니다.');
  }

  return res.data;
}

// API_SPEC 5.10 — CSV 스트리밍. 최대 366일·5만행, 초과 시 400. 응답이 파일이라 apiFetch가
// 아니라 apiDownload를 쓴다(client.ts). 컬럼에 온습도는 없다(스펙에 명시된 컬럼만 온다).
export interface ExportDetectionsQuery {
  teamId: number;
  from?: string;
  to?: string;
  species?: string;
  tz?: string;
}

export async function exportDetections(query: ExportDetectionsQuery) {
  const params = new URLSearchParams({ teamId: String(query.teamId) });
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.species) params.set('species', query.species);
  params.set('tz', query.tz ?? 'Asia/Seoul');

  return apiDownload(`/api/v1/detections/export?${params.toString()}`);
}
