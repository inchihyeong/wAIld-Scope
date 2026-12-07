import { apiFetch } from './client';
import { toKstDateOnly } from '../utils/period';

// FRONTEND_HANDOFF_20260805.md 5장. 팀 구분이 없다(2026-08-05 결정) — teamId를
// 안 보내도 되고 보내도 무시된다. 로그인은 필요하다. 로봇이 둘 이상이 되면 팀
// 필터가 추가될 수 있다고 하니 그때 이 주석도 갱신할 것.
//
// highlights[].type은 계속 늘어나는 확장 어휘라 문자열 리터럴로 좁히지 않는다 —
// 서버가 검증 없이 받은 그대로 넘기므로, 모르는 type도 그대로 통과시켜야 한다.
// type 외에 필드가 더 붙어 올 수도 있다(서버가 원본을 그대로 저장·전달).
export type ReportHighlightType =
  | 'SPECIES_SPIKE'
  | 'ROBOT_FAULT'
  | 'NEW_REGION'
  | 'REID_READY'
  | (string & {});

export interface ReportHighlight {
  type: ReportHighlightType;
  text: string;
}

export interface DailyReportResponse {
  reportId: string;
  reportDate: string; // YYYY-MM-DD, Asia/Seoul 집계일
  title: string;
  summary: string;
  body: string; // 고정 6섹션 마크다운 전문, 최대 64KB (계약 원문 3장)
  highlights: ReportHighlight[];
  model: string;
  language: string;
  generatedAt: string;
  receivedAt: string;
}

// GET /api/v1/reports/daily/{date} — 단건. date는 KST 집계일("YYYY-MM-DD").
// 없는 날짜는 404 REPORT_NOT_FOUND다 — 빈 응답이 아니다. "리포트가 없는 날"(주말·
// 미가동, 정상)과 "요청 자체가 실패한 날"(장애)을 구분해야 해서, 404는 null을
// 반환하고 그 외 실패만 throw한다.
export async function getDailyReport(date: string): Promise<DailyReportResponse | null> {
  const res = await apiFetch<DailyReportResponse>(`/api/v1/reports/daily/${date}`);

  if (res.success && res.data) {
    return res.data;
  }
  if (res.error?.code === 'REPORT_NOT_FOUND') {
    return null;
  }
  throw new Error(res.error?.message ?? '일일 리포트를 불러오지 못했습니다.');
}

// 목록에는 body가 없다 — 본문이 최대 64KB라 30일치면 응답이 커져서, 단건(위)으로
// 한 건씩 가져가라고 경로 자체를 나눴다(문서 5.2).
export interface DailyReportListItem {
  reportId: string;
  reportDate: string;
  title: string;
  summary: string;
  highlights: ReportHighlight[];
  generatedAt: string;
}

export interface GetDailyReportsQuery {
  from?: string; // ISO 인스턴트로 넘기면 KST 날짜로 변환해서 보낸다
  to?: string;
  limit?: number; // 기본 30, 최대 366
}

// GET /api/v1/reports/daily?from=&to=&limit= — 목록. 최근 날짜부터 온다.
export async function getDailyReports(
  query: GetDailyReportsQuery = {}
): Promise<DailyReportListItem[]> {
  const params = new URLSearchParams();
  if (query.from) params.set('from', toKstDateOnly(query.from));
  if (query.to) params.set('to', toKstDateOnly(query.to));
  if (query.limit !== undefined) params.set('limit', String(query.limit));

  const res = await apiFetch<{ items: DailyReportListItem[] }>(
    `/api/v1/reports/daily?${params.toString()}`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '리포트 목록을 불러오지 못했습니다.');
  }

  return res.data.items;
}
