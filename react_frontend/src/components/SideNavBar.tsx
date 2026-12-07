import { useEffect, useState } from 'react';
import { Link, useLocation } from 'react-router-dom';
import DeployRobotModal from './DeployRobotModal';
import overviewIcon from '../assets/home/nav-overview-icon.svg';
import feedIcon from '../assets/home/nav-feed-icon.svg';
import teamIcon from '../assets/home/nav-team-icon.svg';
import statsIcon from '../assets/home/nav-stats-icon.svg';
import mapIcon from '../assets/home/nav-map-icon.svg';
import robotsIcon from '../assets/home/nav-robots-icon.svg';
import reportIcon from '../assets/home/nav-report-icon.svg';
import settingsIcon from '../assets/home/nav-settings-icon.svg';
import './SideNavBar.css';

// 모든 항목에 화면이 있다. 새 항목을 추가할 땐 to를 null로 두지 말 것 —
// 죽은 링크(비활성 버튼)보다야 낫지만, 화면이 없는 채로 남겨두지 않는다.
const NAV_ITEMS = [
  { id: 'overview', label: '개요', to: '/home', icon: overviewIcon, w: 18, h: 18 },
  { id: 'feed', label: '전체 피드', to: '/detections', icon: feedIcon, w: 20, h: 18 },
  { id: 'team', label: '팀 관리', to: '/team-manage', icon: teamIcon, w: 26, h: 19 },
  { id: 'stats', label: '통계 분석', to: '/stats', icon: statsIcon, w: 22, h: 17 },
  // '개체 관리' 항목 없음 — 페이지 비활성화(2026-08-06, App.tsx 라우트 제거 참고).
  { id: 'map', label: '탐지 지도', to: '/map', icon: mapIcon, w: 18, h: 18 },
  { id: 'robots', label: '실시간 주행', to: '/robot-manage', icon: robotsIcon, w: 22, h: 19 },
  { id: 'reports', label: '일일 리포트', to: '/reports', icon: reportIcon, w: 18, h: 20 },
  { id: 'settings', label: '시스템 설정', to: '/settings', icon: settingsIcon, w: 20, h: 20 },
] as const;

// 'individuals'는 더 이상 NAV_ITEMS에 없지만(위 참고), 라우트를 뺀 pages/Individuals.tsx가
// 여전히 `<SideNavBar activeItem="individuals" />`로 부른다 — 그 코드는 안 건드리기로 했으니
// 타입에서만 계속 허용해 준다. 렌더되는 링크가 없어 실질적인 효과는 없다(하이라이트될 항목이 없음).
type NavItemId = (typeof NAV_ITEMS)[number]['id'] | 'individuals';

// 팀이 없어도 의미가 있는 화면 — 개요는 "팀 없음" 안내를, 설정은 계정 정보를 보여준다.
// 나머지는 전부 teamId를 전제로 데이터를 받아오므로 팀이 없으면 실질적으로 못 쓴다.
const TEAMLESS_ACCESSIBLE_ITEMS: ReadonlySet<NavItemId> = new Set<NavItemId>([
  'overview',
  'settings',
]);

interface SideNavBarProps {
  activeItem?: NavItemId;
  // 로봇 배치 모달이 여기(사이드바)에서 뜨는데 목록은 각 페이지가 들고 있어서,
  // 배치 성공을 페이지에 알려줘야 하는 곳(로봇 관리 등)만 넘긴다.
  onRobotCreated?: () => void;
  // 로그인은 했지만 소속 팀이 없는 상태(Home.tsx "팀 없음" 변형)에서만 false로 넘어온다.
  // true(기본값)면 기존과 동일 — 다른 페이지는 애초에 팀이 있어야 진입하므로 항상 true다.
  hasTeam?: boolean;
}

function SideNavBar({ activeItem = 'overview', onRobotCreated, hasTeam = true }: SideNavBarProps) {
  const [deployOpen, setDeployOpen] = useState(false);
  // 모바일 전용 — 데스크톱 폭에서는 CSS가 토글 버튼·백드롭을 아예 숨기므로
  // 이 상태는 항상 false로 남고 아무 영향이 없다.
  const [mobileOpen, setMobileOpen] = useState(false);
  const location = useLocation();

  // 링크를 눌러 페이지가 바뀌면 열려 있던 모바일 드로어를 닫는다 — 안 닫으면
  // 다음 화면 위에 이전 메뉴가 계속 덮인 채로 남는다.
  useEffect(() => {
    setMobileOpen(false);
  }, [location.pathname]);

  return (
    <>
      <button
        type="button"
        className="SideNavBar-toggle"
        onClick={() => setMobileOpen(true)}
        aria-label="메뉴 열기"
        aria-expanded={mobileOpen}
      >
        <span className="SideNavBar-toggle-bar" />
        <span className="SideNavBar-toggle-bar" />
        <span className="SideNavBar-toggle-bar" />
      </button>

      {mobileOpen && (
        <div
          className="SideNavBar-backdrop"
          onClick={() => setMobileOpen(false)}
          aria-hidden="true"
        />
      )}

      <nav
        className={mobileOpen ? 'SideNavBar SideNavBar--open' : 'SideNavBar'}
        aria-label="주요 메뉴"
      >
        <Link to="/home" className="SideNavBar-brand">
          <div className="SideNavBar-brand-text">
            <span className="SideNavBar-brand-name">wAIld scope</span>
            <span className="SideNavBar-brand-tagline">지능형 현장 감시</span>
          </div>
        </Link>

        <button
          type="button"
          className="SideNavBar-close"
          onClick={() => setMobileOpen(false)}
          aria-label="메뉴 닫기"
        >
          ×
        </button>

        <ul className="SideNavBar-list">
          {NAV_ITEMS.map((item) => {
            const locked = !hasTeam && !TEAMLESS_ACCESSIBLE_ITEMS.has(item.id);

            // 잠긴 항목은 Link가 아니라 버튼으로 렌더링해서 클릭해도 이동하지 않는다 —
            // 회색으로만 칠하고 클릭은 여전히 되면 "왜 안 눌리지"로 오해를 산다.
            if (locked) {
              return (
                <li key={item.id} className="SideNavBar-item">
                  <button
                    type="button"
                    className="SideNavBar-link SideNavBar-link--locked"
                    disabled
                    aria-disabled="true"
                    title="먼저 팀을 생성하거나 참여해야 이용할 수 있습니다."
                  >
                    <img src={item.icon} alt="" width={item.w} height={item.h} />
                    <span>{item.label}</span>
                  </button>
                </li>
              );
            }

            return (
              <li key={item.id} className="SideNavBar-item">
                <Link
                  to={item.to}
                  className={
                    item.id === activeItem
                      ? 'SideNavBar-link SideNavBar-link--active'
                      : 'SideNavBar-link'
                  }
                  aria-current={item.id === activeItem ? 'page' : undefined}
                >
                  <img src={item.icon} alt="" width={item.w} height={item.h} />
                  <span>{item.label}</span>
                </Link>
              </li>
            );
          })}
        </ul>

        <div className="SideNavBar-deploy">
          <button
            type="button"
            className="SideNavBar-deploy-button"
            onClick={() => {
              setDeployOpen(true);
              // 라우트 이동과 달리 이건 페이지 전환이 없어서 위 pathname 이펙트가 안
              // 잡아준다 — 모바일 드로어가 모달 뒤에 그대로 남아있지 않도록 직접 닫는다.
              setMobileOpen(false);
            }}
          >
            로봇 배치
          </button>
        </div>

        {deployOpen && (
          <DeployRobotModal onClose={() => setDeployOpen(false)} onCreated={onRobotCreated} />
        )}
      </nav>
    </>
  );
}

export default SideNavBar;
