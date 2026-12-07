import './Sparkline.css';

interface SparklineProps {
  values: number[];
  dates?: string[];
  height?: number;
}

// date(YYYY-MM-DD)를 UTC로 파싱하면 서구권 타임존에서 하루 밀릴 수 있어 시각을 붙여
// 로컬 자정으로 해석시킨다(WeeklyTrendChart와 동일 패턴).
function dateLabelOf(date: string): string {
  const d = new Date(`${date}T00:00:00`);
  return `${d.getMonth() + 1}/${d.getDate()}`;
}

// 좁은 KPI 카드 폭에서 날짜 라벨이 겹치지 않도록 최대 4개(처음·끝 포함)만 고른다.
function pickTickIndices(count: number, maxTicks = 4): number[] {
  if (count <= 1) return count === 1 ? [0] : [];
  if (count <= maxTicks) return Array.from({ length: count }, (_, i) => i);
  const indices = new Set<number>();
  for (let i = 0; i < maxTicks; i++) {
    indices.add(Math.round((i * (count - 1)) / (maxTicks - 1)));
  }
  return Array.from(indices).sort((a, b) => a - b);
}

// KPI 카드①의 미니 추이 그래프. viewBox를 0~100 고정폭으로 두고 부모 너비에 맞춰
// preserveAspectRatio="none"으로 늘린다 — vector-effect로 선 굵기는 늘어나지 않게 한다.
function Sparkline({ values, dates, height = 40 }: SparklineProps) {
  if (values.length === 0) {
    return <div className="Sparkline Sparkline--empty" style={{ height }} />;
  }

  // 백엔드가 특정 날짜에 count를 못 채워 null/undefined가 섞여 오면 Math.max/min 자체가
  // NaN으로 오염되고, 그 지점부터 폴리라인 좌표가 전부 "NaN"이 돼 SVG가 그 뒤로는 아무것도
  // 그리지 않는다(그래프가 중간에 끊겨 보이는 원인) — 값을 쓰기 전에 0(감지 없음)으로 정제한다.
  const safeValues = values.map((v) => (Number.isFinite(v) ? v : 0));

  const width = 100;
  const max = Math.max(...safeValues);
  const min = Math.min(...safeValues);
  const range = max - min || 1;
  const step = safeValues.length > 1 ? width / (safeValues.length - 1) : 0;
  const points = safeValues
    .map((v, i) => `${i * step},${height - ((v - min) / range) * height}`)
    .join(' ');

  // 선만 있으면 값이 얼마나 오르내렸는지 가늠이 안 돼서, 25/50/75% 높이에 옅은
  // 가로 보조선을 깔아 기준점을 준다 — KPI 카드 안이라 숫자 라벨까진 넣지 않는다.
  const gridLines = [0.25, 0.5, 0.75].map((ratio) => height * ratio);
  const tickIndices = dates && dates.length === values.length ? pickTickIndices(values.length) : [];

  return (
    <div className="Sparkline">
      <svg
        className="Sparkline-svg"
        viewBox={`0 0 ${width} ${height}`}
        preserveAspectRatio="none"
        style={{ height }}
      >
        {gridLines.map((y) => (
          <line
            key={y}
            className="Sparkline-grid"
            x1={0}
            x2={width}
            y1={y}
            y2={y}
            vectorEffect="non-scaling-stroke"
          />
        ))}
        {tickIndices.map((i) => (
          <line
            key={`date-${i}`}
            className="Sparkline-grid"
            x1={i * step}
            x2={i * step}
            y1={0}
            y2={height}
            vectorEffect="non-scaling-stroke"
          />
        ))}
        {/* ★ pathLength=100 + CSS stroke-dasharray:100 조합으로 "그려지는" 애니메이션을 넣었었는데,
            브라우저에 따라 pathLength가 dasharray/dashoffset 정규화에 반영되지 않고 실제 기하
            길이(지그재그가 많으면 100을 훌쩍 넘는다) 기준으로 100-보임/100-숨김 패턴이 적용돼
            선 중간이 통째로 안 보이는 버그가 났다(재현 확인됨) — 데이터 문제가 아니라 이 대시
            패턴 자체가 원인이었다. 실제 길이를 JS로 재서 다시 넣기 전까지는 애니메이션 없이
            안전하게 그대로 그린다. */}
        <polyline points={points} className="Sparkline-line" vectorEffect="non-scaling-stroke" />
      </svg>
      {dates && tickIndices.length > 0 && (
        <div className="Sparkline-axis">
          {tickIndices.map((i) => (
            <span
              key={i}
              className="Sparkline-axis-label"
              style={{
                left: `${i * step}%`,
                transform:
                  i === 0 ? 'translateX(0)' : i === values.length - 1 ? 'translateX(-100%)' : 'translateX(-50%)',
              }}
            >
              {dateLabelOf(dates[i])}
            </span>
          ))}
        </div>
      )}
    </div>
  );
}

export default Sparkline;
