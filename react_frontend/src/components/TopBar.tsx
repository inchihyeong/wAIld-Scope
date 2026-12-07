import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import userIcon from '../assets/home/topbar-user-icon.svg';
import { getMe, UserResponse } from '../api/auth';
import './TopBar.css';

interface TopBarProps {
  /** minimal: 팀 없음 화면의 브레드크럼 바. full: 대시보드의 아바타 바. */
  variant: 'minimal' | 'full';
  breadcrumb?: string;
}

// 한국 이름 아바타의 흔한 관례 — 3글자 이상이면 성을 뺀 마지막 2글자만 보여준다
// (예: "인치형" → "치형"). 2글자 이하면 그대로.
function initialsOf(name: string): string {
  return name.length > 2 ? name.slice(-2) : name;
}

function TopBar({ variant, breadcrumb }: TopBarProps) {
  const navigate = useNavigate();
  const [user, setUser] = useState<UserResponse | null>(null);

  // 우측 상단 아바타는 모든 페이지에서 "시스템 설정" 진입점을 겸한다. 표시용 프로필은
  // 가볍게 한 번 받아오고(Settings.tsx와 동일 패턴, 전역 캐시는 없음) 실패해도(비로그인 등)
  // 클릭 자체는 그대로 동작해야 하므로 에러는 조용히 무시한다.
  useEffect(() => {
    let cancelled = false;
    getMe()
      .then((res) => {
        if (!cancelled) setUser(res);
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  const goToSettings = () => navigate('/settings');

  if (variant === 'minimal') {
    return (
      <header className="TopBar TopBar--minimal">
        <span className="TopBar-breadcrumb">{breadcrumb}</span>
        <div className="TopBar-icons">
          <button type="button" className="TopBar-icon-button" onClick={goToSettings} aria-label="시스템 설정">
            <img src={userIcon} alt="" width={20} height={20} />
          </button>
        </div>
      </header>
    );
  }

  return (
    <header className="TopBar TopBar--full">
      <div className="TopBar-actions">
        <button
          type="button"
          className="TopBar-avatar-button"
          onClick={goToSettings}
          aria-label="시스템 설정"
        >
          {user?.profileImage ? (
            <img className="TopBar-avatar-image" src={user.profileImage} alt="" />
          ) : user ? (
            <span className="TopBar-avatar-fallback" aria-hidden="true">
              {initialsOf(user.name)}
            </span>
          ) : null}
        </button>
      </div>
    </header>
  );
}

export default TopBar;
