import './HorizontalBarList.css';

export interface HorizontalBarItem {
  label: string;
  value: number;
  color?: string;
}

interface HorizontalBarListProps {
  items: HorizontalBarItem[];
}

// 로봇별 감지량 비교 · 최다 관측 종 랭킹처럼 "항목별 건수를 막대로 비교"하는 화면에서
// 공용으로 쓴다. items는 호출부가 건수 내림차순으로 정렬해서 넘긴다.
// color를 안 주면(로봇별 감지량) 기본 초록, 종별처럼 색이 정체성을 담당하면 넘겨서 쓴다.
function HorizontalBarList({ items }: HorizontalBarListProps) {
  const max = Math.max(1, ...items.map((item) => item.value));

  return (
    <ul className="HorizontalBarList">
      {items.map((item) => (
        <li key={item.label} className="HorizontalBarList-row">
          <span className="HorizontalBarList-label">{item.label}</span>
          <div className="HorizontalBarList-track">
            <div
              className="HorizontalBarList-bar"
              style={{
                width: `${(item.value / max) * 100}%`,
                ...(item.color ? { background: item.color } : {}),
              }}
            />
          </div>
          <span className="HorizontalBarList-value">{item.value.toLocaleString('ko-KR')}</span>
        </li>
      ))}
    </ul>
  );
}

export default HorizontalBarList;
