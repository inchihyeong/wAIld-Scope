import { FormEvent, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import createTeamIcon from '../assets/team-setup/create-team-icon.svg';
import proceedArrow from '../assets/team-setup/proceed-arrow.svg';
import { createTeam } from '../api/team';
import './CreateTeam.css';

const NAME_MAX_LENGTH = 100;
const DESCRIPTION_MAX_LENGTH = 500;

function CreateTeam() {
  const navigate = useNavigate();
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();

    const trimmedName = name.trim();
    if (!trimmedName) {
      setError('팀 이름을 입력해주세요.');
      return;
    }

    setError(null);
    setSubmitting(true);
    try {
      await createTeam(trimmedName, description.trim());
      navigate('/home');
    } catch (err) {
      setError(err instanceof Error ? err.message : '팀 생성에 실패했습니다.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="CreateTeam">
      <div className="CreateTeam-main">
        <div className="CreateTeam-brand">
          <span>WAILD SCOPE</span>
        </div>

        <form className="CreateTeam-card" onSubmit={handleSubmit}>
          <div className="CreateTeam-accent" aria-hidden="true" />

          <div className="CreateTeam-body">
            <div className="CreateTeam-header">
              <div className="CreateTeam-header-row">
                <img src={createTeamIcon} alt="" width={28} height={19} />
                <h1>새 연구팀 생성</h1>
              </div>
              <p>연구를 함께 진행할 팀의 정보를 입력해주세요.</p>
            </div>

            <div className="CreateTeam-fields">
              <div className="CreateTeam-field">
                <label htmlFor="team-name">
                  팀 이름 <span className="CreateTeam-required">*</span>
                </label>
                <input
                  id="team-name"
                  type="text"
                  value={name}
                  onChange={(event) => setName(event.target.value)}
                  maxLength={NAME_MAX_LENGTH}
                  placeholder="예: 국립생태연구원 - 야생동물 조사팀"
                  disabled={submitting}
                />
              </div>

              <div className="CreateTeam-field">
                <div className="CreateTeam-field-label-row">
                  <label htmlFor="team-description">팀 설명</label>
                  <span className="CreateTeam-optional">선택사항</span>
                </div>
                <textarea
                  id="team-description"
                  value={description}
                  onChange={(event) => setDescription(event.target.value)}
                  maxLength={DESCRIPTION_MAX_LENGTH}
                  placeholder="팀에 대한 간략한 설명을 입력하세요."
                  rows={3}
                  disabled={submitting}
                />
              </div>

              {error && <p className="CreateTeam-error">{error}</p>}

              <div className="CreateTeam-actions">
                <button
                  type="button"
                  className="CreateTeam-button CreateTeam-button--secondary"
                  onClick={() => navigate('/home')}
                  disabled={submitting}
                >
                  이전으로
                </button>
                <button
                  type="submit"
                  className="CreateTeam-button CreateTeam-button--primary"
                  disabled={submitting}
                >
                  <span>{submitting ? '생성 중...' : '팀 생성하기'}</span>
                  <img src={proceedArrow} alt="" width={11} height={11} />
                </button>
              </div>
            </div>
          </div>
        </form>
      </div>
    </div>
  );
}

export default CreateTeam;
