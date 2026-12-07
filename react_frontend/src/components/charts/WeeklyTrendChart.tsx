import './WeeklyTrendChart.css';

export interface WeeklyTrendSpeciesMeta {
  code: string;
  label: string;
  color: string;
}

interface WeeklyTrendChartItem {
  date: string;
  counts: Record<string, number>; // species 코드 → 그날 건수
}

interface WeeklyTrendChartProps {
  items: WeeklyTrendChartItem[];
  // 막대 쌓기 순서 겸 범례 순서 — 호출부가 주간 총합 내림차순으로 정렬해서 넘긴다(종별 분포와 동일 관례).
  species: WeeklyTrendSpeciesMeta[];
}

// date(YYYY-MM-DD)를 UTC로 파싱하면 서구권 타임존에서 하루 밀릴 수 있어 시각을 붙여
// 로컬 자정으로 해석시킨다.
function dateLabelOf(date: string): string {
  const d = new Date(`${date}T00:00:00`);
  return `${d.getMonth() + 1}/${d.getDate()}`;
}

// count가 null/undefined로 오면 합계가 NaN이 되고, 그 NaN이 막대 높이 계산의 공용 분모(max)에
// 그대로 번져 그 주 전체 막대가 다 깨진다(Sparkline과 같은 원인) — 더할 때 0으로 정제한다.
function totalOf(counts: Record<string, number>): number {
  return Object.values(counts).reduce((sum, count) => sum + (Number.isFinite(count) ? count : 0), 0);
}

// 개요 대시보드의 "주간 탐지 추이". 하루 전체 감지 건수를 종별로 색을 나눠 쌓는다 —
// 개체 지정 여부(등록/미지정)로 나누던 이전 버전과 달리, 종 구성을 그대로 보여준다.
function WeeklyTrendChart({ items, species }: WeeklyTrendChartProps) {
  const max = Math.max(1, ...items.map((item) => totalOf(item.counts))) * 1.2;

  return (
    <div className="WeeklyTrendChart">
      {species.length > 0 && (
        <div className="WeeklyTrendChart-legend">
          {species.map((meta) => (
            <span key={meta.code} className="WeeklyTrendChart-legend-item">
              <span className="WeeklyTrendChart-legend-badge" style={{ background: meta.color }} />
              {meta.label}
            </span>
          ))}
        </div>
      )}

      <div className="WeeklyTrendChart-bars">
        {items.map((item) => {
          const total = totalOf(item.counts);
          const visibleSegments = species.filter((meta) => (item.counts[meta.code] ?? 0) > 0);
          const title =
            visibleSegments.length > 0
              ? `${item.date} · ${visibleSegments
                  .map((meta) => `${meta.label} ${item.counts[meta.code]}건`)
                  .join(' · ')} (총 ${total}건)`
              : `${item.date} · 감지 없음`;

          let stacked = 0;

          return (
            <div key={item.date} className="WeeklyTrendChart-col" title={title}>
              <div className="WeeklyTrendChart-track">
                {total > 0 && (() => {
                  // 세그먼트마다 2px 표면 간격이 누적되므로(아래 stacked 루프), 라벨도 그
                  // 누적분만큼 더 띄워야 맨 위 세그먼트와 겹치지 않는다.
                  const stackGapPx = Math.max(0, visibleSegments.length - 1) * 2;
                  return (
                    <span
                      className="WeeklyTrendChart-value"
                      style={{ bottom: `calc(${(total / max) * 100}% + ${stackGapPx + 6}px)` }}
                    >
                      {total}
                    </span>
                  );
                })()}
                {visibleSegments.map((meta, index) => {
                  const count = item.counts[meta.code] ?? 0;
                  const heightPct = (count / max) * 100;
                  const bottomPct = (stacked / max) * 100;
                  stacked += count;
                  // 세그먼트 사이에 2px 표면 간격을 둔다(dataviz 스킬 — 스택 막대 마크 규격).
                  return (
                    <div
                      key={meta.code}
                      className="WeeklyTrendChart-bar"
                      style={{
                        height: `${heightPct}%`,
                        bottom: `calc(${bottomPct}% + ${index * 2}px)`,
                        background: meta.color,
                      }}
                    />
                  );
                })}
              </div>
            </div>
          );
        })}
      </div>
      <div className="WeeklyTrendChart-axis">
        {items.map((item) => (
          <span key={item.date}>{dateLabelOf(item.date)}</span>
        ))}
      </div>
      <p className="WeeklyTrendChart-total">
        이번 기간 총 {items.reduce((sum, item) => sum + totalOf(item.counts), 0).toLocaleString('ko-KR')}건
      </p>
    </div>
  );
}

export default WeeklyTrendChart;
