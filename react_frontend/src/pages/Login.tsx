import { useEffect, useRef, useState, FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import forestRobot from '../assets/login/forest-robot.png';
import googleIcon from '../assets/login/google-icon.svg';
import { loginWithGoogle, loginWithPassword } from '../api/auth';
import './Login.css';

const GOOGLE_CLIENT_ID = process.env.REACT_APP_GOOGLE_CLIENT_ID ?? '';
const GOOGLE_SCRIPT_SRC = 'https://accounts.google.com/gsi/client';

function Login() {
  const navigate = useNavigate();
  const googleButtonRef = useRef<HTMLDivElement>(null);
  const [error, setError] = useState<string | null>(null);
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [passwordLoading, setPasswordLoading] = useState(false);

  useEffect(() => {
    const handleCredentialResponse = async (response: { credential: string }) => {
      setError(null);
      try {
        await loginWithGoogle(response.credential);
        // 팀 유무 분기는 /home이 GET /teams로 직접 판단한다. 여기서 중복 호출하지 않는다.
        navigate('/home');
      } catch (err) {
        setError(err instanceof Error ? err.message : '로그인에 실패했습니다.');
      }
    };

    const initialize = () => {
      if (!window.google || !googleButtonRef.current) return;
      window.google.accounts.id.initialize({
        client_id: GOOGLE_CLIENT_ID,
        callback: handleCredentialResponse,
        ux_mode: 'popup',
      });
      // 실제 구글 버튼은 투명 오버레이로 깔아 두고, 아래의 커스텀 버튼을 그 위에 보여준다.
      window.google.accounts.id.renderButton(googleButtonRef.current, {
        type: 'standard',
        theme: 'outline',
        size: 'large',
        width: 448,
      });
    };

    const existingScript = document.querySelector<HTMLScriptElement>(
      `script[src="${GOOGLE_SCRIPT_SRC}"]`
    );
    if (existingScript) {
      initialize();
      return;
    }

    const script = document.createElement('script');
    script.src = GOOGLE_SCRIPT_SRC;
    script.async = true;
    script.onload = initialize;
    document.body.appendChild(script);
  }, [navigate]);

  // 이메일/비밀번호 로그인 — 성공 응답이 구글 로그인과 완전히 동일한 모양이라
  // 처리(토큰 저장 후 /home 이동)도 그대로 재사용한다. <form onSubmit>이라 Enter로도 제출된다.
  const handlePasswordSubmit = async (event: FormEvent) => {
    event.preventDefault();
    setError(null);
    setPasswordLoading(true);
    try {
      await loginWithPassword(email, password);
      navigate('/home');
    } catch (err) {
      setError(err instanceof Error ? err.message : '로그인에 실패했습니다.');
    } finally {
      setPasswordLoading(false);
    }
  };

  return (
    <div className="Login">
      <div className="Login-left">
        <div className="Login-image-wrap">
          <img src={forestRobot} alt="" className="Login-image" />
          <div className="Login-image-gradient" />
        </div>
        <div className="Login-brand-copy">
          <h1 className="Login-brand-heading">
            <strong><span>Welcome to the</span></strong>
            <strong><span>wAIld scope</span></strong>
          </h1>
          <p className="Login-brand-sub">
            야생의 흔적을 스스로 탐지하고 기록하는<br/>
            AI 야생동불 조사 로봇 서비스
          </p>
        </div>
      </div>

      <div className="Login-right">
        <div className="Login-logo">
          <span className="Login-logo-kicker">DAMBI</span>
          <span className="Login-logo-title">wAIld scope</span>
        </div>

        <div className="Login-form">
          <div className="Login-form-heading">
            <h2>로그인</h2>
            <p>계정에 로그인하여 시작하세요.</p>
          </div>

          <div className="Login-form-action">
            <div className="Login-google-button-wrap">
              <button type="button" className="Login-google-button" tabIndex={-1}>
                <img src={googleIcon} alt="" width={20} height={20} />
                <span>Google 계정으로 계속하기</span>
              </button>
              <div ref={googleButtonRef} className="Login-google-overlay" />
            </div>

            <div className="Login-divider" role="separator">
              <span>또는</span>
            </div>

            <form className="Login-password-form" onSubmit={handlePasswordSubmit}>
              <label className="Login-password-field">
                <span>이메일</span>
                <input
                  type="email"
                  value={email}
                  onChange={(event) => setEmail(event.target.value)}
                  placeholder="you@example.com"
                  autoComplete="email"
                  required
                />
              </label>
              <label className="Login-password-field">
                <span>비밀번호</span>
                <input
                  type="password"
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                  placeholder="••••••••"
                  autoComplete="current-password"
                  required
                />
              </label>
              <button type="submit" className="Login-password-submit" disabled={passwordLoading}>
                {passwordLoading ? '로그인 중...' : '이메일로 로그인'}
              </button>
            </form>

            {error && <p className="Login-form-error">{error}</p>}
            <p className="Login-form-hint">처음이시면 자동으로 가입됩니다</p>
          </div>
        </div>

        <div className="Login-footer">
          <a href="/privacy">개인정보 처리방침</a>
          <span aria-hidden="true">•</span>
          <a href="/terms">이용약관</a>
        </div>
      </div>
    </div>
  );
}

export default Login;
