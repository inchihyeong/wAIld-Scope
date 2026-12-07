import './RadialGauge.css';

interface RadialGaugeProps {
  value: number;
  label: string;
  size?: number;
  strokeWidth?: number;
}

// 평균 신뢰도 카드②의 원형 게이지. value는 0~1이고, 12시 방향에서 시계 방향으로 채운다.
function RadialGauge({ value, label, size = 80, strokeWidth = 8 }: RadialGaugeProps) {
  const radius = (size - strokeWidth) / 2;
  const circumference = 2 * Math.PI * radius;
  const filled = Math.min(Math.max(value, 0), 1);
  const center = size / 2;

  return (
    <div className="RadialGauge" style={{ width: size, height: size }}>
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
        <circle
          className="RadialGauge-track"
          cx={center}
          cy={center}
          r={radius}
          strokeWidth={strokeWidth}
        />
        <circle
          className="RadialGauge-fill"
          cx={center}
          cy={center}
          r={radius}
          strokeWidth={strokeWidth}
          strokeDasharray={circumference}
          strokeDashoffset={circumference * (1 - filled)}
          transform={`rotate(-90 ${center} ${center})`}
        />
      </svg>
      <span className="RadialGauge-label">{label}</span>
    </div>
  );
}

export default RadialGauge;
