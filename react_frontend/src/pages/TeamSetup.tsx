import { useNavigate } from 'react-router-dom';
import badgeIcon from '../assets/team-setup/badge-icon.svg';
import createTeamIcon from '../assets/team-setup/create-team-icon.svg';
import joinTeamIcon from '../assets/team-setup/join-team-icon.svg';
import proceedArrow from '../assets/team-setup/proceed-arrow.svg';
import helpIcon from '../assets/team-setup/help-icon.svg';
import './TeamSetup.css';

function TeamSetup() {
  const navigate = useNavigate();

  const handleCreateTeam = () => {
    navigate('/team-setup/create');
  };

  const handleJoinTeam = () => {
    navigate('/team-setup/join');
  };

  const handleSkip = () => {
    navigate('/success');
  };

  return (
    <div className="TeamSetup">
      <div className="TeamSetup-decoration" aria-hidden="true">
        <div className="TeamSetup-decoration-ring TeamSetup-decoration-ring--1" />
        <div className="TeamSetup-decoration-ring TeamSetup-decoration-ring--2" />
        <div className="TeamSetup-decoration-ring TeamSetup-decoration-ring--3" />
      </div>

      <div className="TeamSetup-card">
        <div className="TeamSetup-context">
          <div className="TeamSetup-context-top">
            <div className="TeamSetup-badge">
              <img src={badgeIcon} alt="" width={11} height={11} />
              <span>WAILD SCOPE SETUP</span>
            </div>
            <h1 className="TeamSetup-heading">팀 등록을 시작하시겠어요?</h1>
            <p className="TeamSetup-description">
              효율적인 협업과 데이터 관리를 위해 소속 팀을 등록하거나 새로운
              팀을 생성하세요.
            </p>
          </div>

          <div className="TeamSetup-progress">
            <div className="TeamSetup-progress-bar">
              <span className="TeamSetup-progress-segment TeamSetup-progress-segment--active" />
              <span className="TeamSetup-progress-segment" />
              <span className="TeamSetup-progress-segment" />
            </div>
            <span className="TeamSetup-progress-label">
              Step 1 of 3: Workspace Setup
            </span>
          </div>
        </div>

        <div className="TeamSetup-actions">
          <button
            type="button"
            className="TeamSetup-action-card"
            onClick={handleCreateTeam}
          >
            <div className="TeamSetup-action-card-head">
              <span className="TeamSetup-action-icon">
                <img src={createTeamIcon} alt="" width={28} height={19} />
              </span>
              <h2>새 팀 생성</h2>
            </div>
            <p className="TeamSetup-action-card-body">
              연구소나 프로젝트 팀을 새롭게 개설합니다. 관리자 권한이
              부여됩니다.
            </p>
            <span className="TeamSetup-action-proceed">
              Proceed
              <img src={proceedArrow} alt="" width={11} height={11} />
            </span>
          </button>

          <button
            type="button"
            className="TeamSetup-action-card"
            onClick={handleJoinTeam}
          >
            <div className="TeamSetup-action-card-head">
              <span className="TeamSetup-action-icon">
                <img src={joinTeamIcon} alt="" width={26} height={19} />
              </span>
              <h2>기존 팀 합류</h2>
            </div>
            <p className="TeamSetup-action-card-body">
              이미 생성된 팀의 초대 코드를 입력하여 참여합니다. 초대장이
              필요합니다.
            </p>
            <span className="TeamSetup-action-proceed">
              Proceed
              <img src={proceedArrow} alt="" width={11} height={11} />
            </span>
          </button>

          <div className="TeamSetup-footer">
            <a href="/help" className="TeamSetup-footer-link">
              <img src={helpIcon} alt="" width={13} height={13} />
              <span>Help Center</span>
            </a>
            <button
              type="button"
              className="TeamSetup-footer-skip"
              onClick={handleSkip}
            >
              Skip for now
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

export default TeamSetup;
