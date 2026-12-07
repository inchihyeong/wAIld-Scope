import { FormEvent, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import joinIcon from '../assets/join-team/join-icon.svg';
import arrowIconWhite from '../assets/join-team/arrow-icon-white.svg';
import lockIcon from '../assets/join-team/lock-icon.svg';
import { joinTeamByCode, JoinTeamRequestResponse } from '../api/team';
import './JoinTeam.css';

function JoinTeam() {
  const navigate = useNavigate();
  const [code, setCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [result, setResult] = useState<JoinTeamRequestResponse | null>(null);

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();

    const trimmedCode = code.trim();
    if (!trimmedCode) {
      setError('초대 코드를 입력해주세요.');
      return;
    }

    setError(null);
    setSubmitting(true);
    try {
      const res = await joinTeamByCode(trimmedCode);
      setResult(res);
    } catch (err) {
      setError(err instanceof Error ? err.message : '참여 신청에 실패했습니다.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="JoinTeam">
      <div className="JoinTeam-brand">
        <h1>wAIld scope</h1>
        <p>Clinical Precision Data Platform</p>
      </div>

      <div className="JoinTeam-card">
        <div className="JoinTeam-accent" aria-hidden="true" />

        {result ? (
          <>
            <div className="JoinTeam-icon-wrap">
              <div className="JoinTeam-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" width="28" height="28" fill="none">
                  <path
                    d="M5 13l4 4L19 7"
                    stroke="var(--bento-accent)"
                    strokeWidth="2.5"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                  />
                </svg>
              </div>
            </div>
            <h2>참여 신청 완료</h2>
            <p className="JoinTeam-description">
              {result.teamName} 관리자의 승인을 기다리는 중입니다. 승인되면 팀
              목록에 자동으로 표시됩니다.
            </p>
            <div className="JoinTeam-actions">
              <button
                type="button"
                className="JoinTeam-button JoinTeam-button--secondary"
                onClick={() => navigate('/home')}
              >
                이전으로
              </button>
            </div>
          </>
        ) : (
          <form onSubmit={handleSubmit}>
            <div className="JoinTeam-icon-wrap">
              <div className="JoinTeam-icon" aria-hidden="true">
                <img src={joinIcon} alt="" width={36} height={24} />
              </div>
            </div>
            <h2>기존 팀 합류</h2>
            <p className="JoinTeam-description">
              팀 관리자로부터 받은 초대 코드를 입력하여 연구팀에 참여하세요.
            </p>

            <div className="JoinTeam-field">
              <div className="JoinTeam-field-label-row">
                <label htmlFor="join-code">초대 코드</label>
                <span className="JoinTeam-required">* 필수</span>
              </div>
              <input
                id="join-code"
                type="text"
                value={code}
                onChange={(event) => setCode(event.target.value.toUpperCase())}
                placeholder="예: WS-123-ABC"
                disabled={submitting}
                autoComplete="off"
              />
            </div>

            {error && <p className="JoinTeam-error">{error}</p>}

            <div className="JoinTeam-actions">
              <button
                type="submit"
                className="JoinTeam-button JoinTeam-button--primary"
                disabled={submitting}
              >
                <span>{submitting ? '신청 중...' : '팀 합류하기'}</span>
                <img src={arrowIconWhite} alt="" width={13} height={13} />
              </button>
              <button
                type="button"
                className="JoinTeam-button JoinTeam-button--secondary"
                onClick={() => navigate('/home')}
                disabled={submitting}
              >
                이전으로
              </button>
            </div>
          </form>
        )}
      </div>

      <div className="JoinTeam-trust">
        <img src={lockIcon} alt="" width={9} height={12} />
        <span>Secure End-to-End Encryption</span>
      </div>
    </div>
  );
}

export default JoinTeam;
