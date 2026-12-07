// 값이 없을 때의 표시 문자. 0과 "데이터 없음"을 화면에서 구분하기 위해 필요하다.
export const EMPTY_TEXT = '—';

// KPI 숫자 표시 규칙: null/undefined/NaN은 '—', 그 외는 천단위 구분 기호.
// 서버가 내려준 0은 진짜 0이므로 '0'으로 그린다 — `?? 0`으로 얼버무리면 안 된다.
export function formatCount(value: number | null | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return EMPTY_TEXT;
  }
  return value.toLocaleString('ko-KR');
}

// 서버 시각은 전부 UTC ISO-8601(0.2b). 한국시간 변환은 클라이언트 몫이다.
export function formatKstTime(iso: string | null | undefined): string {
  if (!iso) {
    return EMPTY_TEXT;
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return EMPTY_TEXT;
  }
  return date.toLocaleString('ko-KR', {
    timeZone: 'Asia/Seoul',
    dateStyle: 'short',
    timeStyle: 'short',
  });
}

// confidence는 0~1 소수(0.9234)로 온다. 표시는 정수 퍼센트로 통일한다.
export function formatConfidence(value: number | null | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return EMPTY_TEXT;
  }
  return `${Math.round(value * 100)}%`;
}

// durationMs는 관측 구간 길이다("1.8초간 관측"). 초 단위 1자리 소수로 보여준다.
export function formatDuration(ms: number | null | undefined): string {
  if (typeof ms !== 'number' || Number.isNaN(ms)) {
    return EMPTY_TEXT;
  }
  return `${(ms / 1000).toFixed(1)}초`;
}

// 감지 응답에는 species 코드만 온다(API_SPEC 0.8) — 종 마스터(api/species.ts)에서 캐시해
// 둔 맵으로 한글 이름을 찾는다. 마스터에 아직 없는 코드는 코드 그대로 보여준다(화면이 깨지지 않게).
export function formatSpeciesName(
  code: string,
  speciesMap: Record<string, { nameKo: string }>
): string {
  return speciesMap[code]?.nameKo ?? code;
}

// 개체 카드의 "마지막 관측"용 — 절대 시각보다 얼마나 최근인지가 더 중요한 자리라 상대 표현을 쓴다.
export function formatRelativeKorean(iso: string | null | undefined): string {
  if (!iso) {
    return EMPTY_TEXT;
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return EMPTY_TEXT;
  }

  const diffMin = Math.floor((Date.now() - date.getTime()) / 60000);
  if (diffMin < 1) return '방금 전';
  if (diffMin < 60) return `${diffMin}분 전`;
  const diffHour = Math.floor(diffMin / 60);
  if (diffHour < 24) return `${diffHour}시간 전`;
  const diffDay = Math.floor(diffHour / 24);
  if (diffDay < 30) return `${diffDay}일 전`;
  const diffMonth = Math.floor(diffDay / 30);
  if (diffMonth < 12) return `${diffMonth}개월 전`;
  return `${Math.floor(diffMonth / 12)}년 전`;
}
