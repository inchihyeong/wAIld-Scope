import './HourlyChart.css';
import { formatCount } from '../../utils/format';

interface HourlyChartItem {
  hour: number;
  count: number;
  compareCount?: number;
}

interface HourlyChartProps {
  items: HourlyChartItem[];
}

// "적당히 둥근" 눈금 간격을 고른다 — 1/2/5/10의 배수 중 max/tickCount 이상인 가장 작은 값.
// 최댓값을 그대로 4등분하면 3.25, 7.5처럼 지저분한 눈금이 나와서 보조선에 쓰기 어렵다.
function niceTickStep(max: number, tickCount = 4): number {
  const rough = max / tickCount;
  const magnitude = Math.pow(10, Math.floor(Math.log10(Math.max(rough, 1))));
  const normalized = rough / magnitude;
  const step = normalized <= 1 ? 1 : normalized <= 2 ? 2 : normalized <= 5 ? 5 : 10;
  return Math.max(1, step * magnitude);
}

// 시간대별 활동 패턴(API_SPEC 5.6). items는 항상 24개 고정이라 그대로 순서대로 그린다.
// compareCount가 있으면(compare=true) 옅은 막대를 뒤에 깔아 같은 칸에 겹쳐 보여준다.
function HourlyChart({ items }: HourlyChartProps) {
  // count/compareCount 중 하나라도 null/undefined로 오면 Math.max 전체가 NaN으로 오염돼
  // 모든 막대 높이(%)가 깨진다(Sparkline과 같은 원인) — 쓰기 전에 0으로 정제한다.
  const safeItems = items.map((item) => ({
    ...item,
    count: Number.isFinite(item.count) ? item.count : 0,
    compareCount:
      item.compareCount === undefined
        ? undefined
        : Number.isFinite(item.compareCount)
          ? item.compareCount
          : 0,
  }));
  const rawMax = Math.max(1, ...safeItems.map((item) => Math.max(item.count, item.compareCount ?? 0)));
  const tickStep = niceTickStep(rawMax);
  const max = Math.ceil(rawMax / tickStep) * tickStep;
  const ticks: number[] = [];
  for (let value = 0; value <= max; value += tickStep) ticks.push(value);

  return (
    <div className="HourlyChart">
      <div className="HourlyChart-plot">
        <div className="HourlyChart-yaxis">
          {ticks.map((tick) => (
            <span key={tick} style={{ bottom: `${(tick / max) * 100}%` }}>
              {formatCount(tick)}
            </span>
          ))}
        </div>
        <div className="HourlyChart-main">
          <div className="HourlyChart-bars">
            <div className="HourlyChart-gridlines">
              {ticks.map((tick) => (
                <span
                  key={tick}
                  className={`HourlyChart-gridline${tick === 0 ? ' HourlyChart-gridline--base' : ''}`}
                  style={{ bottom: `${(tick / max) * 100}%` }}
                />
              ))}
            </div>
            {safeItems.map((item) => (
              <div key={item.hour} className="HourlyChart-col" title={`${item.hour}시 · ${item.count}건`}>
                <div className="HourlyChart-track">
                  {item.compareCount !== undefined && (
                    <div
                      className="HourlyChart-bar HourlyChart-bar--compare"
                      style={{ height: `${(item.compareCount / max) * 100}%` }}
                    />
                  )}
                  <div
                    className="HourlyChart-bar HourlyChart-bar--main"
                    style={{ height: `${(item.count / max) * 100}%` }}
                  />
                </div>
              </div>
            ))}
          </div>
          <div className="HourlyChart-axis">
            {items.map((item) => (
              <span key={item.hour}>{item.hour % 4 === 0 ? `${item.hour}시` : ''}</span>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

export default HourlyChart;
