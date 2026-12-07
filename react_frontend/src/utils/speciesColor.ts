// 종 마스터의 colorHex가 비어 있으면(백엔드가 아직 색을 안 채운 종) 전부 같은 회색
// 폴백으로 떨어져서 도넛 차트가 "종별로 색이 다른데 실제로는 한 색"처럼 보인다.
// 색맹 안전성 검증을 통과한 고정 순서 8색 팔레트로 대신 채운다(순환 배정, dataviz 스킬 참고).
const SPECIES_FALLBACK_PALETTE = [
  '#2a78d6', // blue
  '#eb6834', // orange
  '#1baf7a', // aqua
  '#eda100', // yellow
  '#e87ba4', // magenta
  '#008300', // green
  '#4a3aa7', // violet
  '#e34948', // red
];

export function getSpeciesColor(colorHex: string | null | undefined, index: number): string {
  return colorHex ?? SPECIES_FALLBACK_PALETTE[index % SPECIES_FALLBACK_PALETTE.length];
}
