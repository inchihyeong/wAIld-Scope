// 통계 페이지 기간 프리셋 → API의 from/to(UTC ISO, 초 단위, API_SPEC 0.5) 변환.
export type PeriodPreset = 'all' | 'today' | '7d' | '30d' | '90d';

export const PERIOD_PRESETS: { id: PeriodPreset; label: string }[] = [
  { id: 'all', label: '전체 기간' },
  { id: 'today', label: '오늘' },
  { id: '7d', label: '7일' },
  { id: '30d', label: '30일' },
  { id: '90d', label: '90일' },
];

const KST_OFFSET_MS = 9 * 60 * 60 * 1000;

// "전체 기간"의 시작점. from/to 생략 시 엔드포인트마다 기본값이 다르다(/stats/summary는
// 최근 7일, /detections·/map 계열은 전체) — 어느 쪽이든 항상 "전체"가 되도록 생략 대신
// from을 명시적으로 계산해 넘긴다.
//
// 진짜 시작(epoch)을 그대로 쓰면 안 된다 — java_backend StatsPeriod.MAX_LENGTH가 조회
// 기간을 최대 366일로 막고, 넘기면 /stats/summary 등이 400 INVALID_INPUT을 던진다
// (통계 페이지에서 "통계 데이터를 불러오지 못했습니다"로 나타난 원인). 366일 한도 안쪽인
// 365일 전으로 잡는다 — 아직 1년치 데이터가 쌓이지 않은 단계라 사실상 "전체"와 같다.
const ALL_TIME_DAYS = 365;

function toApiIso(date: Date): string {
  return date.toISOString().replace(/\.\d{3}Z$/, 'Z');
}

// "오늘"은 KST 자정 기준으로 끊는다 — UTC 자정으로 끊으면 한국 시각 오전 9시에
// 날짜가 바뀌어 버린다(API_SPEC 5.11의 tz 파라미터를 둔 이유와 같다).
function kstTodayStart(now: Date): Date {
  const kst = new Date(now.getTime() + KST_OFFSET_MS);
  const midnightKstMs = Date.UTC(kst.getUTCFullYear(), kst.getUTCMonth(), kst.getUTCDate());
  return new Date(midnightKstMs - KST_OFFSET_MS);
}

// ★ 어떤 프리셋도 from/to를 생략하지 않는다 — 예전엔 '7일'만 "API 기본값(생략 시 최근 7일)과
// 같다"고 보고 그냥 생략(return {})했는데, 그 기본값은 /stats/* 계열(StatsPeriod.of())에만 있다.
// 이 함수를 같이 쓰는 탐지지도 API(/detections/map · /detections/heatmap)는 from/to가 null이면
// 위 주석대로 날짜 조건 자체가 빠져 "7일" 필터가 실제로는 전체 기간이 돼버렸다
// (지도에서 7일이 30일보다 마커가 더 많이 나오던 버그의 원인). 생략에 기대지 않고 항상 계산한다.
export function getPeriodRange(preset: PeriodPreset, now: Date = new Date()): { from?: string; to?: string } {
  if (preset === 'today') return { from: toApiIso(kstTodayStart(now)), to: toApiIso(now) };

  const days =
    preset === 'all' ? ALL_TIME_DAYS : preset === '7d' ? 7 : preset === '30d' ? 30 : 90;
  const from = new Date(now.getTime() - days * 24 * 60 * 60 * 1000);
  return { from: toApiIso(from), to: toApiIso(now) };
}

// 개요 대시보드의 "주간 탐지 추이"용 — /stats/summary와 달리 /detections 목록은
// from/to를 생략하면 전체 기간이 되어버려서(기본 7일 생략이 없음), 여기는 명시적으로
// 계산해서 넘겨야 한다. StatsPeriod.DEFAULT_DAYS(7)과 같은 길이로 맞춘다.
export function getLast7DaysRange(now: Date = new Date()): { from: string; to: string } {
  const from = new Date(now.getTime() - 7 * 24 * 60 * 60 * 1000);
  return { from: toApiIso(from), to: toApiIso(now) };
}

// 필터 바의 "2023.10.01 - 2023.10.07" 같은 날짜 범위 표시용.
export function formatPeriodRange(preset: PeriodPreset, now: Date = new Date()): string {
  // "전체 기간"은 실제 계산된 날짜 범위(365일 전 ~ 오늘) 대신 그대로 이름표를 보여준다.
  if (preset === 'all') return '전체 기간';

  const range = getPeriodRange(preset, now);
  // getPeriodRange는 이제 모든 프리셋에서 from/to를 채워 주지만, 안전망으로 폴백은 남겨둔다.
  const from = range.from ? new Date(range.from) : new Date(now.getTime() - 7 * 24 * 60 * 60 * 1000);
  const to = range.to ? new Date(range.to) : now;

  const fmt = (d: Date) =>
    d.toLocaleDateString('ko-KR', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).replace(/\. /g, '.').replace(/\.$/, '');

  return `${fmt(from)} - ${fmt(to)}`;
}

// 통계 페이지의 "직접 입력" — <input type="date"> 값(시간대 없는 달력 날짜) 그대로 받는다.
export interface CustomDateRange {
  from: string; // "YYYY-MM-DD"
  to: string;
}

// "YYYY-MM-DD"를 그 날짜의 KST 00:00:00에 해당하는 UTC 인스턴트로 바꾼다.
// kstTodayStart와 같은 공식(UTC 자정 - 9시간)이다.
function parseKstDateStart(dateStr: string): Date {
  const [year, month, day] = dateStr.split('-').map(Number);
  return new Date(Date.UTC(year, month - 1, day) - KST_OFFSET_MS);
}

// to는 그 날짜의 KST 23:59:59.999까지 포함해야 마지막 날 데이터가 통째로 들어간다.
export function getCustomPeriodRange(range: CustomDateRange): { from: string; to: string } {
  const fromMs = parseKstDateStart(range.from).getTime();
  const toNextDayMs = parseKstDateStart(range.to).getTime() + 24 * 60 * 60 * 1000;
  return {
    from: toApiIso(new Date(fromMs)),
    to: toApiIso(new Date(toNextDayMs - 1)),
  };
}

export function formatCustomPeriodRange(range: CustomDateRange): string {
  const fmt = (d: string) => d.replace(/-/g, '.');
  return `${fmt(range.from)} - ${fmt(range.to)}`;
}

// Gold 조회 API 전용 — FRONTEND_HANDOFF_20260805.md 2장. Gold의 observed_date는
// Core AI가 이미 KST로 끊어 놓은 날짜라, /stats/summary 같은 기존 API의 UTC 시각
// from/to와 규약이 다르다("YYYY-MM-DD", 양끝 포함, tz 파라미터 없음).
// ISO 인스턴트(UTC)를 그 순간의 KST 날짜 문자열로 바꾼다 — 표시용이 아니라 쿼리
// 파라미터 변환용이라 formatKstTime과 별도로 둔다.
export function toKstDateOnly(iso: string): string {
  const kst = new Date(new Date(iso).getTime() + KST_OFFSET_MS);
  const y = kst.getUTCFullYear();
  const m = String(kst.getUTCMonth() + 1).padStart(2, '0');
  const d = String(kst.getUTCDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

// 오늘 KST 날짜("YYYY-MM-DD") — 리포트 조회·날짜 피커 상한 등에 쓴다.
export function todayKstDateOnly(now: Date = new Date()): string {
  return toKstDateOnly(now.toISOString());
}
