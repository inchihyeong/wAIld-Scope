import { Link } from 'react-router-dom';
import './Success.css';

function Success() {
  return (
    <div className="Success">
      <div className="Success-card">
        <div className="Success-icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="32" height="32" fill="none">
            <path
              d="M5 13l4 4L19 7"
              stroke="#fff"
              strokeWidth="2.5"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
          </svg>
        </div>
        <h1>로그인 성공</h1>
        <p>wAIld scope에 오신 것을 환영합니다.</p>
        <Link to="/" className="Success-link">
          로그인 화면으로 돌아가기
        </Link>
      </div>
    </div>
  );
}

export default Success;
