import './DonutChart.css';

export interface DonutSegment {
  label: string;
  value: number;
  color: string;
  // 클릭 식별용 — label은 화면 표시 이름(예: 종 한글명)이라 값이 겹치거나 바뀔 수 있어
  // 별도로 둔다. 없으면 이 세그먼트는 클릭 대상에서 빠진다(검수율 도넛처럼 클릭이
  // 필요 없는 곳은 안 넘겨도 된다).
  id?: string;
}

interface DonutChartProps {
  segments: DonutSegment[];
  centerLabel?: string;
  size?: number;
  onSegmentClick?: (segment: DonutSegment) => void;
  // 크로스필터 중인 id — 나머지 조각을 흐리게 하고, 그 조각만 굵게 키워서 눈에 띄게 한다.
  selectedId?: string;
}

const BASE_STROKE_WIDTH = 16;
// 선택 조각만 두껍게 — 반지름(중심선 위치)은 그대로 두고 굵기만 안팎으로 키우므로
// 다른 조각과의 각도 경계가 어긋나지 않는다(반지름을 바꾸면 호 길이 계산이 틀어진다).
const SELECTED_STROKE_WIDTH = 24;

// 종별 분포(5.7) 도넛. segments는 이미 건수 내림차순으로 온다고 가정한다(서버 정렬).
function DonutChart({ segments, centerLabel, size = 120, onSegmentClick, selectedId }: DonutChartProps) {
  const total = segments.reduce((sum, seg) => sum + seg.value, 0);
  const radius = size / 2 - 8;
  const circumference = 2 * Math.PI * radius;
  const center = size / 2;

  let drawn = 0;
  const arcs = segments.map((seg) => {
    const fraction = seg.value / total;
    const dash = fraction * circumference;
    const offset = -drawn;
    drawn += dash;
    return { seg, dash, offset };
  });

  // 선택된 조각을 그리기 순서상 맨 마지막(=맨 위)으로 옮긴다 — 두꺼워진 스트로크가
  // 이웃 조각에 가려 반쯤 잘려 보이는 걸 막는다. 각도 계산(dash/offset)은 원래 순서
  // 그대로 위에서 이미 끝났으니 여기선 그리는 순서만 바꾼다.
  const orderedArcs = (() => {
    if (selectedId === undefined) return arcs;
    const index = arcs.findIndex((arc) => arc.seg.id === selectedId);
    if (index === -1) return arcs;
    const copy = [...arcs];
    const [selectedArc] = copy.splice(index, 1);
    copy.push(selectedArc);
    return copy;
  })();

  return (
    <div className="DonutChart" style={{ width: size, height: size }}>
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} style={{ overflow: 'visible' }}>
        <g transform={`rotate(-90 ${center} ${center})`}>
          {total === 0 ? (
            <circle cx={center} cy={center} r={radius} className="DonutChart-empty" strokeWidth={16} />
          ) : (
            orderedArcs.map(({ seg, dash, offset }) => {
              const clickable = onSegmentClick && seg.id !== undefined;
              const isSelected = seg.id !== undefined && seg.id === selectedId;
              const dimmed = selectedId !== undefined && !isSelected;
              return (
                <circle
                  key={seg.id ?? seg.label}
                  cx={center}
                  cy={center}
                  r={radius}
                  fill="none"
                  stroke={seg.color}
                  strokeWidth={isSelected ? SELECTED_STROKE_WIDTH : BASE_STROKE_WIDTH}
                  strokeDasharray={`${dash} ${circumference - dash}`}
                  strokeDashoffset={offset}
                  opacity={dimmed ? 0.35 : 1}
                  className={clickable ? 'DonutChart-segment DonutChart-segment--clickable' : 'DonutChart-segment'}
                  onClick={clickable ? () => onSegmentClick(seg) : undefined}
                  role={clickable ? 'button' : undefined}
                  aria-label={clickable ? seg.label : undefined}
                  tabIndex={clickable ? 0 : undefined}
                  onKeyDown={
                    clickable
                      ? (event) => {
                          if (event.key === 'Enter' || event.key === ' ') {
                            event.preventDefault();
                            onSegmentClick(seg);
                          }
                        }
                      : undefined
                  }
                />
              );
            })
          )}
        </g>
      </svg>
      {centerLabel && <div className="DonutChart-center">{centerLabel}</div>}
    </div>
  );
}

export default DonutChart;
