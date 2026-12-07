// 달의 위상은 날짜만으로 계산되는 순수 값이라 API가 필요 없다 — 야행성 종 활동과
// 조도의 상관관계를 볼 때 참고하라고 통계 페이지에 표시한다.

export interface MoonPhase {
  age: number; // 삭(신월) 이후 경과일, 0~29.53
  illumination: number; // 0~1
  label: string;
}

const SYNODIC_MONTH_DAYS = 29.530588853;
// 기준 삭(신월): 2000-01-06 18:14 UTC.
const KNOWN_NEW_MOON_UTC_MS = Date.UTC(2000, 0, 6, 18, 14, 0);
const MS_PER_DAY = 24 * 60 * 60 * 1000;

function moonPhaseLabel(age: number): string {
  if (age < 1.84) return '삭';
  if (age < 5.53) return '초승달';
  if (age < 9.22) return '상현달';
  if (age < 12.91) return '차오르는 달';
  if (age < 16.61) return '보름달';
  if (age < 20.3) return '기우는 달';
  if (age < 23.99) return '하현달';
  if (age < 27.68) return '그믐달';
  return '삭';
}

export function getMoonPhase(date: Date = new Date()): MoonPhase {
  const diffDays = (date.getTime() - KNOWN_NEW_MOON_UTC_MS) / MS_PER_DAY;
  const age = ((diffDays % SYNODIC_MONTH_DAYS) + SYNODIC_MONTH_DAYS) % SYNODIC_MONTH_DAYS;
  const illumination = (1 - Math.cos((age / SYNODIC_MONTH_DAYS) * 2 * Math.PI)) / 2;
  return { age, illumination, label: moonPhaseLabel(age) };
}
