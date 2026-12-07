import { FormEvent, useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { createRobot, RobotCreatedResponse } from '../api/robot';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import './DeployRobotModal.css';

interface DeployRobotModalProps {
  onClose: () => void;
  // 배치가 실제로 성공한 시점(닫기 전, 폼 제출 직후)에 한 번 호출한다 — 배치 화면을 띄운
  // 페이지가 목록을 그 즉시 다시 받아오도록. "완료" 버튼을 누를 때까지 기다리면 사용자가
  // 새로고침해야만 반영되는 원래 문제가 그대로 남는다.
  onCreated?: () => void;
}

// 등록(API_SPEC 4.3)은 OWNER·MANAGER 전용이라, 그 권한을 가진 팀만 선택지로 보여준다.
// 사이드바 어디서든 열 수 있는 전역 액션이라 팀 목록을 이 모달이 직접 받아온다 —
// TeamManage의 "로봇 추가" 폼과 같은 API를 쓰지만 페이지 상태에 얹혀 있지 않다.
function DeployRobotModal({ onClose, onCreated }: DeployRobotModalProps) {
  // 현재 페이지에서 선택돼 있던 팀을 기본값으로 삼는다 — 그 팀을 관리할 권한이 없으면
  // (예: MEMBER로만 속한 팀) 관리 가능한 첫 팀으로 대체한다.
  const { teamId: globalTeamId } = useSelectedTeam();
  const [teams, setTeams] = useState<TeamSummaryResponse[] | null>(null);
  const [teamsError, setTeamsError] = useState<string | null>(null);
  const [teamId, setTeamId] = useState<number | null>(null);

  const [name, setName] = useState('');
  const [deviceId, setDeviceId] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [created, setCreated] = useState<RobotCreatedResponse | null>(null);

  useEffect(() => {
    let cancelled = false;
    getMyTeams()
      .then((items) => {
        if (cancelled) return;
        const manageable = items.filter(
          (team) => team.myRole === 'OWNER' || team.myRole === 'MANAGER'
        );
        setTeams(manageable);
        setTeamId(
          globalTeamId !== null && manageable.some((team) => team.id === globalTeamId)
            ? globalTeamId
            : (manageable[0]?.id ?? null)
        );
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setTeamsError(err instanceof Error ? err.message : '팀 정보를 불러오지 못했습니다.');
        }
      });
    return () => {
      cancelled = true;
    };
  }, [globalTeamId]);

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    document.addEventListener('keydown', handleKeyDown);
    return () => document.removeEventListener('keydown', handleKeyDown);
  }, [onClose]);

  const handleCopyUid = (uid: string) => {
    navigator.clipboard?.writeText(uid).catch(() => {});
  };

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const trimmedName = name.trim();
    const trimmedDeviceId = deviceId.trim();
    if (teamId === null || !trimmedName || !trimmedDeviceId) return;

    setSubmitError(null);
    setSubmitting(true);
    createRobot(teamId, trimmedName, trimmedDeviceId)
      .then((robot) => {
        setCreated(robot);
        setName('');
        setDeviceId('');
        onCreated?.();
      })
      .catch((err: unknown) => {
        setSubmitError(err instanceof Error ? err.message : '로봇 배치에 실패했습니다.');
      })
      .finally(() => setSubmitting(false));
  };

  const selectedTeamName = teams?.find((team) => team.id === teamId)?.name ?? '';

  // 사이드바 어디서든 여는 모달인데, 이 컴포넌트 자체가 SideNavBar 안에서 렌더링된다
  // (SideNavBar.tsx). SideNavBar는 position: sticky라 자체 스태킹 컨텍스트를 만들고,
  // 그 안에 갇힌 채로는 z-index를 아무리 올려도 형제 트리(Home-body) 쪽의 카카오맵·이미지처럼
  // 자기만의 스태킹 컨텍스트를 만드는 요소에 가려질 수 있다 — 실제로 그렇게 겪었다.
  // body로 포탈해서 조상 스태킹 컨텍스트 전체를 벗어나는 게 근본적인 해결책이다.
  return createPortal(
    <div className="DeployRobotModal-backdrop" onClick={onClose}>
      <div
        className="DeployRobotModal-card"
        role="dialog"
        aria-modal="true"
        aria-label="로봇 배치"
        onClick={(event) => event.stopPropagation()}
      >
        <button type="button" className="DeployRobotModal-close" onClick={onClose} aria-label="닫기">
          ×
        </button>

        <h2 className="DeployRobotModal-title">로봇 배치</h2>
        <p className="DeployRobotModal-desc">
          새 로봇을 팀에 등록합니다. 로봇 UID는 서버가 자동으로 부여합니다.
          디바이스 ID는 실제 로봇(라즈베리파이/젯슨)에 설정된 값과 정확히 일치해야
          그 로봇과 연결됩니다.
        </p>

        {teamsError ? (
          <p className="DeployRobotModal-empty DeployRobotModal-empty--error">{teamsError}</p>
        ) : teams === null ? (
          <p className="DeployRobotModal-empty">불러오는 중...</p>
        ) : teams.length === 0 ? (
          <p className="DeployRobotModal-empty">
            로봇을 배치하려면 OWNER 또는 MANAGER 권한을 가진 팀이 있어야 합니다.
          </p>
        ) : created ? (
          <div className="DeployRobotModal-success">
            <p className="DeployRobotModal-success-label">{selectedTeamName}에 배치 완료</p>
            <p className="DeployRobotModal-success-name">{created.name}</p>
            <div className="DeployRobotModal-success-uid">
              <span>{created.robotUid}</span>
              <button type="button" onClick={() => handleCopyUid(created.robotUid)}>
                UID 복사
              </button>
            </div>
            <div className="DeployRobotModal-actions">
              <button
                type="button"
                className="DeployRobotModal-secondary-button"
                onClick={() => setCreated(null)}
              >
                더 배치하기
              </button>
              <button type="button" className="DeployRobotModal-primary-button" onClick={onClose}>
                완료
              </button>
            </div>
          </div>
        ) : (
          <form className="DeployRobotModal-form" onSubmit={handleSubmit}>
            <label className="DeployRobotModal-field">
              <span>팀</span>
              {teams.length > 1 ? (
                <select
                  value={teamId ?? ''}
                  onChange={(event) => setTeamId(Number(event.target.value))}
                  disabled={submitting}
                >
                  {teams.map((team) => (
                    <option key={team.id} value={team.id}>
                      {team.name}
                    </option>
                  ))}
                </select>
              ) : (
                <p className="DeployRobotModal-static-value">{selectedTeamName}</p>
              )}
            </label>

            <label className="DeployRobotModal-field">
              <span>로봇 이름</span>
              <input
                type="text"
                value={name}
                onChange={(event) => setName(event.target.value)}
                placeholder="예: 담비 1호"
                maxLength={100}
                disabled={submitting}
              />
            </label>

            <label className="DeployRobotModal-field">
              <span>디바이스 ID</span>
              <input
                type="text"
                value={deviceId}
                onChange={(event) => setDeviceId(event.target.value)}
                placeholder="예: JIRI-CAM-01"
                maxLength={128}
                disabled={submitting}
              />
            </label>

            {submitError && <p className="DeployRobotModal-error">{submitError}</p>}

            <div className="DeployRobotModal-actions">
              <button
                type="submit"
                className="DeployRobotModal-primary-button"
                disabled={submitting || !name.trim() || !deviceId.trim()}
              >
                {submitting ? '배치 중...' : '배치'}
              </button>
            </div>
          </form>
        )}
      </div>
    </div>,
    document.body
  );
}

export default DeployRobotModal;
