import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import { getMe, logout, UserResponse } from '../api/auth';
import { formatKstTime } from '../utils/format';
import './Settings.css';

function Settings() {
  const navigate = useNavigate();

  const [user, setUser] = useState<UserResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const [loggingOut, setLoggingOut] = useState(false);

  // 팀 소속과 무관한 화면이라(1.4 GET /users/me) 다른 페이지와 달리 팀 게이트가 없다 —
  // 팀이 없는 사용자도 자기 계정 정보는 봐야 한다.
  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError(null);

    getMe()
      .then((res) => {
        if (!cancelled) setUser(res);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setError(err instanceof Error ? err.message : '내 정보를 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [reloadKey]);

  const handleLogout = () => {
    setLoggingOut(true);
    logout()
      .then(() => navigate('/', { replace: true }))
      .catch(() => setLoggingOut(false));
  };

  return (
    <div className="Settings">
      <SideNavBar activeItem="settings" />
      <div className="Settings-body">
        <TopBar variant="full" />
        <main className="Settings-content">
          <header className="Settings-header">
            <h1>시스템 설정</h1>
          </header>

          <section className="Settings-panel">
            <h2 className="Settings-panel-title">계정</h2>
            {loading ? (
              <p className="Settings-panel-empty">불러오는 중...</p>
            ) : error ? (
              <div className="Settings-panel-empty Settings-panel-empty--error">
                <p>{error}</p>
                <div className="Settings-panel-empty-actions">
                  <button type="button" onClick={() => setReloadKey((key) => key + 1)}>
                    다시 시도
                  </button>
                  <button type="button" onClick={() => navigate('/')}>
                    로그인 화면으로
                  </button>
                </div>
              </div>
            ) : (
              user && (
                <div className="Settings-account">
                  {user.profileImage ? (
                    <img className="Settings-avatar" src={user.profileImage} alt="" />
                  ) : (
                    <span className="Settings-avatar Settings-avatar--fallback" aria-hidden="true">
                      {user.name.slice(0, 1)}
                    </span>
                  )}
                  <div className="Settings-account-info">
                    <span className="Settings-account-name">{user.name}</span>
                    <span className="Settings-account-email">{user.email}</span>
                    <span className="Settings-account-joined">
                      가입일 {formatKstTime(user.createdAt)}
                    </span>
                  </div>
                  <button
                    type="button"
                    className="Settings-logout-button"
                    disabled={loggingOut}
                    onClick={handleLogout}
                  >
                    {loggingOut ? '로그아웃 중...' : '로그아웃'}
                  </button>
                </div>
              )
            )}
          </section>
        </main>
      </div>
    </div>
  );
}

export default Settings;
