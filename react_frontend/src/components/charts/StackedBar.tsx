import './StackedBar.css';

export interface StackedBarSegment {
  label: string;
  value: number;
  color: string;
}

interface StackedBarProps {
  segments: StackedBarSegment[];
  formatValue?: (value: number) => string;
}

// 검수 진행 현황(0.10)·신뢰도 구간처럼 "전체를 몇 구간으로 나눠 비율로 본다"는
// 화면에서 공용으로 쓰는 가로 스택 바 + 범례.
function StackedBar({ segments, formatValue }: StackedBarProps) {
  const total = segments.reduce((sum, seg) => sum + seg.value, 0);

  return (
    <div className="StackedBar">
      <div className="StackedBar-track">
        {total === 0 ? (
          <div className="StackedBar-empty" />
        ) : (
          segments.map((seg) => (
            <div
              key={seg.label}
              className="StackedBar-segment"
              style={{ width: `${(seg.value / total) * 100}%`, background: seg.color }}
              title={`${seg.label} · ${seg.value}`}
            />
          ))
        )}
      </div>
      <ul className="StackedBar-legend">
        {segments.map((seg) => (
          <li key={seg.label} className="StackedBar-legend-item">
            <span className="StackedBar-legend-dot" style={{ background: seg.color }} />
            <span className="StackedBar-legend-label">{seg.label}</span>
            <span className="StackedBar-legend-value">
              {formatValue ? formatValue(seg.value) : seg.value.toLocaleString('ko-KR')}
            </span>
          </li>
        ))}
      </ul>
    </div>
  );
}

export default StackedBar;
