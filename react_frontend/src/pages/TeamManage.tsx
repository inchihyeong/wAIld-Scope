import { FormEvent, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import TeamSwitcher from '../components/TeamSwitcher';
import {
  getMyTeams,
  TeamRole,
  TeamSummaryResponse,
  getTeamMembers,
  TeamMemberResponse,
  changeMemberRole,
  removeMember,
  leaveTeam,
  deleteTeam,
  getJoinCode,
  issueJoinCode,
  getJoinRequests,
  JoinRequestResponse,
  approveJoinRequest,
  rejectJoinRequest,
} from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getRobots, createRobot, deleteRobot, RobotSummaryResponse } from '../api/robot';
import { formatKstTime } from '../utils/format';
import './TeamManage.css';

const ROLE_LABEL: Record<TeamRole, string> = {
  OWNER: 'OWNER',
  MANAGER: 'MANAGER',
  MEMBER: 'MEMBER',
};

type ConfirmState =
  | { action: 'remove'; userId: number; name: string }
  | { action: 'transfer'; userId: number; name: string }
  | { action: 'removeRobot'; robotUid: string; name: string }
  | { action: 'leave' }
  | { action: 'deleteTeam' }
  | null;

function TeamManage() {
  const navigate = useNavigate();

  // 게이트 — 대상 팀을 정한다. 이름/역할은 teams + teamId에서 파생시킨다(아래 참고).
  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);

  const [members, setMembers] = useState<TeamMemberResponse[]>([]);
  const [membersLoading, setMembersLoading] = useState(true);
  const [membersError, setMembersError] = useState<string | null>(null);

  const [robots, setRobots] = useState<RobotSummaryResponse[]>([]);
  const [robotsLoading, setRobotsLoading] = useState(true);
  const [robotsError, setRobotsError] = useState<string | null>(null);
  const [newRobotName, setNewRobotName] = useState('');
  const [newRobotDeviceId, setNewRobotDeviceId] = useState('');
  const [addingRobot, setAddingRobot] = useState(false);
  const [addRobotError, setAddRobotError] = useState<string | null>(null);

  const [joinCode, setJoinCode] = useState<string | null>(null);
  const [joinCodeLoading, setJoinCodeLoading] = useState(false);
  const [joinCodeError, setJoinCodeError] = useState<string | null>(null);
  const [issuingCode, setIssuingCode] = useState(false);

  const [joinRequests, setJoinRequests] = useState<JoinRequestResponse[]>([]);
  const [requestsLoading, setRequestsLoading] = useState(false);
  const [requestsError, setRequestsError] = useState<string | null>(null);

  const [actionError, setActionError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState<ConfirmState>(null);
  const [busyUserId, setBusyUserId] = useState<number | null>(null);
  const [busyRobotUid, setBusyRobotUid] = useState<string | null>(null);
  const [busyRequestId, setBusyRequestId] = useState<number | null>(null);
  const [leaving, setLeaving] = useState(false);
  const [deletingTeam, setDeletingTeam] = useState(false);
  const [deleteNameInput, setDeleteNameInput] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  // 팀 이름·역할은 teams + teamId에서 파생시킨다. state로 이중 보관하면 서로 어긋날 수 있다.
  const selectedTeam = teams.find((team) => team.id === teamId) ?? null;
  const teamName = selectedTeam?.name ?? '';
  const myRole = selectedTeam?.myRole ?? null;

  // 가입 신청 조회/처리·초대 코드 발급(재발급)은 OWNER·MANAGER 전용이다(API_SPEC 0.3).
  // 초대 코드 "조회"는 팀원 전체로 열려 있다(2026-08-05) — 코드를 공유해 사람을 데려오는 건
  // MEMBER 도 할 수 있는 일이라, 아래 joinCode 조회 effect는 이 플래그를 안 쓴다.
  const canManage = myRole === 'OWNER' || myRole === 'MANAGER';

  useEffect(() => {
    let cancelled = false;
    setGateLoading(true);
    setGateError(null);

    getMyTeams()
      .then((items) => {
        if (cancelled) return;
        if (items.length === 0) {
          navigate('/home', { replace: true });
          return;
        }
        setTeams(items);
        // 새로고침(reloadKey)에서는 선택된 팀을 유지한다. 최초 진입이거나 선택된 팀이
        // 더 이상 목록에 없을 때(예: 제거됨)만 가장 먼저 합류한 팀으로 되돌린다.
        setTeamId((current) =>
          current !== null && items.some((team) => team.id === current)
            ? current
            : items[0].id
        );
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        setGateError(err instanceof Error ? err.message : '팀 정보를 불러오지 못했습니다.');
      })
      .finally(() => {
        if (cancelled) return;
        setGateLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [navigate, reloadKey, setTeamId]);

  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    setMembersLoading(true);
    setMembersError(null);

    getTeamMembers(teamId)
      .then((items) => {
        if (!cancelled) setMembers(items);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setMembersError(err instanceof Error ? err.message : '팀원 목록을 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setMembersLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, reloadKey]);

  // 로봇 목록 조회는 팀원 전체 가능(API_SPEC 4.1). 등록만 OWNER·MANAGER 전용이다.
  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    setRobotsLoading(true);
    setRobotsError(null);

    getRobots(teamId)
      .then((items) => {
        if (!cancelled) setRobots(items);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setRobotsError(err instanceof Error ? err.message : '로봇 목록을 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setRobotsLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, reloadKey]);

  useEffect(() => {
    if (teamId === null) {
      setJoinCode(null);
      return;
    }
    let cancelled = false;
    setJoinCodeLoading(true);
    setJoinCodeError(null);

    getJoinCode(teamId)
      .then((res) => {
        if (!cancelled) setJoinCode(res.joinCode);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setJoinCodeError(err instanceof Error ? err.message : '초대 코드를 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setJoinCodeLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, reloadKey]);

  useEffect(() => {
    if (teamId === null || !canManage) {
      setJoinRequests([]);
      return;
    }
    let cancelled = false;
    setRequestsLoading(true);
    setRequestsError(null);

    getJoinRequests(teamId)
      .then((items) => {
        if (!cancelled) setJoinRequests(items);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setRequestsError(
            err instanceof Error ? err.message : '가입 신청 목록을 불러오지 못했습니다.'
          );
        }
      })
      .finally(() => {
        if (!cancelled) setRequestsLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, canManage, reloadKey]);

  // 어떤 조작이든 성공하면 세 목록 + 내 권한(myRole)까지 통째로 다시 받는다.
  // 소유권 양도처럼 내 권한이 바뀌는 경우가 있어 부분 갱신보다 안전하다.
  const refreshAll = () => setReloadKey((key) => key + 1);

  // 팀을 바꾸면 이전 팀 기준으로 떠 있던 확인창·에러는 의미가 없어진다.
  const handleTeamChange = (nextTeamId: number) => {
    setActionError(null);
    setConfirming(null);
    setDeleteNameInput('');
    setTeamId(nextTeamId);
  };

  const handleRoleSelect = (member: TeamMemberResponse, nextRole: TeamRole) => {
    if (nextRole === member.role || teamId === null) return;

    if (nextRole === 'OWNER') {
      // 소유권 양도는 되돌리기 번거로운 조작이라 확인 절차를 한 단계 둔다(API_SPEC 3.8 권장 사항).
      setConfirming({ action: 'transfer', userId: member.userId, name: member.name });
      return;
    }

    setActionError(null);
    setBusyUserId(member.userId);
    changeMemberRole(teamId, member.userId, nextRole)
      .then(refreshAll)
      .catch((err: unknown) => {
        setActionError(err instanceof Error ? err.message : '권한 변경에 실패했습니다.');
      })
      .finally(() => setBusyUserId(null));
  };

  const handleConfirm = () => {
    if (!confirming || teamId === null) return;

    if (confirming.action === 'removeRobot') {
      const { robotUid } = confirming;
      setActionError(null);
      setBusyRobotUid(robotUid);
      deleteRobot(robotUid)
        .then(() => {
          setConfirming(null);
          refreshAll();
        })
        .catch((err: unknown) => {
          setActionError(err instanceof Error ? err.message : '로봇 삭제에 실패했습니다.');
        })
        .finally(() => setBusyRobotUid(null));
      return;
    }

    if (confirming.action === 'leave') {
      setActionError(null);
      setLeaving(true);
      leaveTeam(teamId)
        .then(() => {
          setConfirming(null);
          // 방금 나간 팀은 더 이상 내 목록에 없다 — 게이트 이펙트가 다른 팀으로 자동
          // 전환하거나(남은 팀 있음), 팀이 하나도 없으면 /home으로 보낸다.
          refreshAll();
        })
        .catch((err: unknown) => {
          setActionError(err instanceof Error ? err.message : '팀 나가기에 실패했습니다.');
        })
        .finally(() => setLeaving(false));
      return;
    }

    if (confirming.action === 'deleteTeam') {
      setActionError(null);
      setDeletingTeam(true);
      deleteTeam(teamId)
        .then(() => {
          setConfirming(null);
          setDeleteNameInput('');
          // 방금 지운 팀이 유령으로 남지 않도록 즉시 비운다 — 게이트 이펙트가 남은 팀으로
          // 전환하거나(있으면), 하나도 없으면 /home으로 보낸다.
          setTeamId(null);
          refreshAll();
        })
        .catch((err: unknown) => {
          setActionError(err instanceof Error ? err.message : '팀 삭제에 실패했습니다.');
        })
        .finally(() => setDeletingTeam(false));
      return;
    }

    const { action, userId } = confirming;

    setActionError(null);
    setBusyUserId(userId);
    const task =
      action === 'remove'
        ? removeMember(teamId, userId)
        : changeMemberRole(teamId, userId, 'OWNER');

    task
      .then(() => {
        setConfirming(null);
        refreshAll();
      })
      .catch((err: unknown) => {
        setActionError(err instanceof Error ? err.message : '요청을 처리하지 못했습니다.');
      })
      .finally(() => setBusyUserId(null));
  };

  const handleIssueCode = () => {
    if (teamId === null) return;
    setActionError(null);
    setIssuingCode(true);
    issueJoinCode(teamId)
      .then((res) => setJoinCode(res.joinCode))
      .catch((err: unknown) => {
        setActionError(err instanceof Error ? err.message : '초대 코드 발급에 실패했습니다.');
      })
      .finally(() => setIssuingCode(false));
  };

  const handleCopyCode = () => {
    if (!joinCode) return;
    navigator.clipboard?.writeText(joinCode).catch(() => {});
  };

  const handleAddRobot = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const name = newRobotName.trim();
    const deviceId = newRobotDeviceId.trim();
    if (teamId === null || !name || !deviceId) return;

    setAddRobotError(null);
    setAddingRobot(true);
    createRobot(teamId, name, deviceId)
      .then(() => {
        setNewRobotName('');
        setNewRobotDeviceId('');
        refreshAll();
      })
      .catch((err: unknown) => {
        setAddRobotError(err instanceof Error ? err.message : '로봇 추가에 실패했습니다.');
      })
      .finally(() => setAddingRobot(false));
  };

  const handleCopyRobotUid = (uid: string) => {
    navigator.clipboard?.writeText(uid).catch(() => {});
  };

  const handleApprove = (request: JoinRequestResponse) => {
    if (teamId === null) return;
    setActionError(null);
    setBusyRequestId(request.id);
    approveJoinRequest(teamId, request.id)
      .then(refreshAll)
      .catch((err: unknown) => {
        setActionError(err instanceof Error ? err.message : '승인에 실패했습니다.');
      })
      .finally(() => setBusyRequestId(null));
  };

  const handleReject = (request: JoinRequestResponse) => {
    if (teamId === null) return;
    setActionError(null);
    setBusyRequestId(request.id);
    rejectJoinRequest(teamId, request.id)
      .then(refreshAll)
      .catch((err: unknown) => {
        setActionError(err instanceof Error ? err.message : '거절에 실패했습니다.');
      })
      .finally(() => setBusyRequestId(null));
  };

  // MANAGER는 MEMBER만 내보낼 수 있다(동료 MANAGER 축출 방지). OWNER는 자신 제외 전부 가능.
  const canRemove = (member: TeamMemberResponse) => {
    if (member.isMe) return false;
    if (myRole === 'OWNER') return true;
    if (myRole === 'MANAGER') return member.role === 'MEMBER';
    return false;
  };

  if (gateLoading) {
    return <div className="TeamManage-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="TeamManage-status">
        <p className="TeamManage-status-error">{gateError}</p>
        <div className="TeamManage-status-actions">
          <button type="button" className="TeamManage-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="TeamManage-status-button TeamManage-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="TeamManage">
      <SideNavBar activeItem="team" />
      <div className="TeamManage-body">
        <TopBar variant="full" />
        <main className="TeamManage-content">
          <header className="TeamManage-header">
            <h1>팀 관리</h1>
            {teams.length > 1 ? (
              <TeamSwitcher
                teams={teams}
                selectedTeamId={teamId}
                onSelect={handleTeamChange}
                className="TeamManage-team-switcher"
              />
            ) : (
              <p>{teamName}</p>
            )}
            {selectedTeam?.description && (
              <p className="TeamManage-description">{selectedTeam.description}</p>
            )}
          </header>

          {actionError && <p className="TeamManage-action-error">{actionError}</p>}

          <section className="TeamManage-panel">
            <h2 className="TeamManage-panel-title">팀원 목록</h2>
            {membersLoading ? (
              <p className="TeamManage-panel-empty">불러오는 중...</p>
            ) : membersError ? (
              <p className="TeamManage-panel-empty TeamManage-panel-empty--error">
                {membersError}
              </p>
            ) : members.length === 0 ? (
              <p className="TeamManage-panel-empty">팀원이 없습니다.</p>
            ) : (
              <ul className="TeamManage-member-list">
                {members.map((member) => (
                  <li key={member.userId} className="TeamManage-member">
                    <div className="TeamManage-member-info">
                      <span className="TeamManage-member-name">
                        {member.name}
                        {member.isMe && <span className="TeamManage-member-me">나</span>}
                      </span>
                      <span className="TeamManage-member-email">{member.email}</span>
                      <span className="TeamManage-member-joined">
                        합류: {formatKstTime(member.joinedAt)}
                      </span>
                    </div>

                    <div className="TeamManage-member-actions">
                      {myRole === 'OWNER' && !member.isMe ? (
                        <select
                          className="TeamManage-role-select"
                          value={member.role}
                          disabled={busyUserId === member.userId || confirming !== null}
                          onChange={(event) =>
                            handleRoleSelect(member, event.target.value as TeamRole)
                          }
                        >
                          <option value="MEMBER">MEMBER</option>
                          <option value="MANAGER">MANAGER</option>
                          <option value="OWNER">OWNER (소유권 양도)</option>
                        </select>
                      ) : (
                        <span
                          className={`TeamManage-role-badge TeamManage-role-badge--${member.role.toLowerCase()}`}
                        >
                          {ROLE_LABEL[member.role]}
                        </span>
                      )}

                      {confirming?.action === 'remove' && confirming.userId === member.userId ? (
                        <span className="TeamManage-confirm">
                          {confirming.name}님을 제거할까요?
                          <button
                            type="button"
                            className="TeamManage-confirm-button TeamManage-confirm-button--danger"
                            disabled={busyUserId === member.userId}
                            onClick={handleConfirm}
                          >
                            제거
                          </button>
                          <button
                            type="button"
                            className="TeamManage-confirm-button"
                            onClick={() => setConfirming(null)}
                          >
                            취소
                          </button>
                        </span>
                      ) : (
                        canRemove(member) && (
                          <button
                            type="button"
                            className="TeamManage-remove-button"
                            disabled={confirming !== null}
                            onClick={() =>
                              setConfirming({
                                action: 'remove',
                                userId: member.userId,
                                name: member.name,
                              })
                            }
                          >
                            제거
                          </button>
                        )
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            )}

            {confirming?.action === 'transfer' && (
              <p className="TeamManage-transfer-confirm">
                {confirming.name}님에게 소유권을 넘기면 회원님은 MANAGER로 변경됩니다. 계속할까요?
                <button
                  type="button"
                  className="TeamManage-confirm-button TeamManage-confirm-button--danger"
                  disabled={busyUserId === confirming.userId}
                  onClick={handleConfirm}
                >
                  소유권 양도
                </button>
                <button
                  type="button"
                  className="TeamManage-confirm-button"
                  onClick={() => setConfirming(null)}
                >
                  취소
                </button>
              </p>
            )}
          </section>

          <section className="TeamManage-panel">
            <h2 className="TeamManage-panel-title">로봇</h2>
            {robotsLoading ? (
              <p className="TeamManage-panel-empty">불러오는 중...</p>
            ) : robotsError ? (
              <p className="TeamManage-panel-empty TeamManage-panel-empty--error">
                {robotsError}
              </p>
            ) : robots.length === 0 ? (
              <p className="TeamManage-panel-empty">등록된 로봇이 없습니다.</p>
            ) : (
              <ul className="TeamManage-robot-list">
                {robots.map((robot) => (
                  <li key={robot.robotUid} className="TeamManage-robot">
                    <div className="TeamManage-robot-info">
                      <span className="TeamManage-robot-name">{robot.name}</span>
                    </div>
                    <div className="TeamManage-robot-actions">
                      <span className="TeamManage-robot-status">
                        최근 접속 {formatKstTime(robot.lastSeenAt)}
                      </span>
                      <button
                        type="button"
                        className="TeamManage-robot-copy"
                        onClick={() => handleCopyRobotUid(robot.robotUid)}
                      >
                        UID 복사
                      </button>

                      {confirming?.action === 'removeRobot' &&
                      confirming.robotUid === robot.robotUid ? (
                        <span className="TeamManage-confirm">
                          {confirming.name}을(를) 삭제할까요?
                          <button
                            type="button"
                            className="TeamManage-confirm-button TeamManage-confirm-button--danger"
                            disabled={busyRobotUid === robot.robotUid}
                            onClick={handleConfirm}
                          >
                            삭제
                          </button>
                          <button
                            type="button"
                            className="TeamManage-confirm-button"
                            onClick={() => setConfirming(null)}
                          >
                            취소
                          </button>
                        </span>
                      ) : (
                        myRole === 'OWNER' && (
                          <button
                            type="button"
                            className="TeamManage-remove-button"
                            disabled={confirming !== null}
                            onClick={() =>
                              setConfirming({
                                action: 'removeRobot',
                                robotUid: robot.robotUid,
                                name: robot.name,
                              })
                            }
                          >
                            삭제
                          </button>
                        )
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            )}

            {canManage && (
              <form className="TeamManage-robot-add" onSubmit={handleAddRobot}>
                <input
                  type="text"
                  className="TeamManage-robot-add-input"
                  value={newRobotName}
                  onChange={(event) => setNewRobotName(event.target.value)}
                  placeholder="새 로봇 이름"
                  maxLength={100}
                  disabled={addingRobot}
                />
                <input
                  type="text"
                  className="TeamManage-robot-add-input"
                  value={newRobotDeviceId}
                  onChange={(event) => setNewRobotDeviceId(event.target.value)}
                  placeholder="디바이스 ID"
                  maxLength={128}
                  disabled={addingRobot}
                />
                <button
                  type="submit"
                  className="TeamManage-robot-add-button"
                  disabled={addingRobot || !newRobotName.trim() || !newRobotDeviceId.trim()}
                >
                  {addingRobot ? '추가 중...' : '로봇 추가'}
                </button>
              </form>
            )}
            {addRobotError && <p className="TeamManage-action-error">{addRobotError}</p>}
          </section>

          {canManage && (
            <section className="TeamManage-panel">
              <h2 className="TeamManage-panel-title">가입 신청</h2>
              {requestsLoading ? (
                <p className="TeamManage-panel-empty">불러오는 중...</p>
              ) : requestsError ? (
                <p className="TeamManage-panel-empty TeamManage-panel-empty--error">
                  {requestsError}
                </p>
              ) : joinRequests.length === 0 ? (
                <p className="TeamManage-panel-empty">대기 중인 가입 신청이 없습니다.</p>
              ) : (
                <ul className="TeamManage-request-list">
                  {joinRequests.map((request) => (
                    <li key={request.id} className="TeamManage-request">
                      <div className="TeamManage-request-info">
                        <span className="TeamManage-request-name">{request.userName}</span>
                        <span className="TeamManage-request-email">{request.userEmail}</span>
                        <span className="TeamManage-request-time">
                          신청: {formatKstTime(request.requestedAt)}
                        </span>
                      </div>
                      <div className="TeamManage-request-actions">
                        <button
                          type="button"
                          className="TeamManage-approve-button"
                          disabled={busyRequestId === request.id}
                          onClick={() => handleApprove(request)}
                        >
                          승인
                        </button>
                        <button
                          type="button"
                          className="TeamManage-reject-button"
                          disabled={busyRequestId === request.id}
                          onClick={() => handleReject(request)}
                        >
                          거절
                        </button>
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          )}

          <section className="TeamManage-panel">
            <h2 className="TeamManage-panel-title">초대 코드</h2>
            {joinCodeLoading ? (
              <p className="TeamManage-panel-empty">불러오는 중...</p>
            ) : joinCodeError ? (
              <p className="TeamManage-panel-empty TeamManage-panel-empty--error">
                {joinCodeError}
              </p>
            ) : (
              <div className="TeamManage-code">
                {joinCode ? (
                  <>
                    <span className="TeamManage-code-value">{joinCode}</span>
                    <button type="button" className="TeamManage-code-copy" onClick={handleCopyCode}>
                      복사
                    </button>
                  </>
                ) : (
                  <span className="TeamManage-code-empty">
                    {canManage ? '발급된 코드가 없습니다.' : '아직 발급된 코드가 없습니다. 관리자에게 발급을 요청하세요.'}
                  </span>
                )}
                {/* 발급/재발급은 여전히 관리자 전용 — 조회만 팀원 전체로 열었다. */}
                {canManage && (
                  <button
                    type="button"
                    className="TeamManage-code-issue"
                    disabled={issuingCode}
                    onClick={handleIssueCode}
                  >
                    {issuingCode ? '발급 중...' : joinCode ? '재발급' : '발급'}
                  </button>
                )}
              </div>
            )}
            {joinCode && canManage && (
              <p className="TeamManage-code-hint">재발급하면 기존 코드는 즉시 무효화됩니다.</p>
            )}
          </section>

          <section className="TeamManage-panel">
            <h2 className="TeamManage-panel-title">다른 팀</h2>
            <p className="TeamManage-other-team-desc">
              새 팀을 만들거나 초대 코드로 다른 팀에 합류할 수 있습니다.
            </p>
            <div className="TeamManage-other-team-actions">
              <button
                type="button"
                className="TeamManage-other-team-button TeamManage-other-team-button--primary"
                onClick={() => navigate('/team-setup/create')}
              >
                새 팀 생성
              </button>
              <button
                type="button"
                className="TeamManage-other-team-button"
                onClick={() => navigate('/team-setup/join')}
              >
                다른 팀 참가
              </button>
            </div>
          </section>

          <section className="TeamManage-panel">
            <h2 className="TeamManage-panel-title">팀 나가기</h2>
            {myRole === 'OWNER' ? (
              selectedTeam && selectedTeam.memberCount > 1 ? (
                <p className="TeamManage-panel-empty">
                  OWNER는 바로 나갈 수 없습니다. 팀원 목록에서 다른 팀원에게 소유권을 먼저
                  넘겨주세요.
                </p>
              ) : (
                <p className="TeamManage-panel-empty">
                  팀에 나 혼자뿐이라 넘겨줄 사람이 없습니다. 팀을 없애려면 아래 &quot;팀
                  삭제&quot;를 이용하세요.
                </p>
              )
            ) : confirming?.action === 'leave' ? (
              <p className="TeamManage-transfer-confirm">
                정말 &quot;{teamName}&quot; 팀에서 나가시겠어요?
                <button
                  type="button"
                  className="TeamManage-confirm-button TeamManage-confirm-button--danger"
                  disabled={leaving}
                  onClick={handleConfirm}
                >
                  {leaving ? '나가는 중...' : '나가기'}
                </button>
                <button
                  type="button"
                  className="TeamManage-confirm-button"
                  onClick={() => setConfirming(null)}
                >
                  취소
                </button>
              </p>
            ) : (
              <button
                type="button"
                className="TeamManage-remove-button"
                disabled={confirming !== null}
                onClick={() => setConfirming({ action: 'leave' })}
              >
                팀 나가기
              </button>
            )}
          </section>

          {myRole === 'OWNER' && (
            <section className="TeamManage-panel TeamManage-panel--danger">
              <h2 className="TeamManage-panel-title">팀 삭제</h2>
              <p className="TeamManage-danger-desc">
                {selectedTeam && selectedTeam.memberCount > 1
                  ? '팀을 삭제하면 다른 팀원 전원이 이 팀에 더 이상 접근할 수 없게 됩니다. 감지 기록은 남지만 되돌릴 수 없습니다.'
                  : '팀을 삭제하면 되돌릴 수 없습니다. 감지 기록은 남습니다.'}
              </p>

              {robotsLoading ? (
                <p className="TeamManage-panel-empty">로봇 목록 확인 중...</p>
              ) : robots.length > 0 ? (
                <p className="TeamManage-panel-empty TeamManage-panel-empty--error">
                  로봇 {robots.length}대가 남아 있어 팀을 삭제할 수 없습니다. 위 &quot;로봇&quot;
                  목록에서 먼저 모두 삭제해주세요.
                </p>
              ) : confirming?.action === 'deleteTeam' ? (
                <div className="TeamManage-delete-confirm">
                  <p>
                    정말 &quot;{teamName}&quot; 팀을 삭제할까요? 확인을 위해 팀 이름을 그대로
                    입력하세요.
                  </p>
                  <input
                    type="text"
                    className="TeamManage-delete-confirm-input"
                    value={deleteNameInput}
                    onChange={(event) => setDeleteNameInput(event.target.value)}
                    placeholder={teamName}
                    disabled={deletingTeam}
                    autoFocus
                  />
                  <div className="TeamManage-delete-confirm-actions">
                    <button
                      type="button"
                      className="TeamManage-confirm-button TeamManage-confirm-button--danger"
                      disabled={deletingTeam || deleteNameInput !== teamName}
                      onClick={handleConfirm}
                    >
                      {deletingTeam ? '삭제 중...' : '팀 삭제'}
                    </button>
                    <button
                      type="button"
                      className="TeamManage-confirm-button"
                      disabled={deletingTeam}
                      onClick={() => {
                        setConfirming(null);
                        setDeleteNameInput('');
                      }}
                    >
                      취소
                    </button>
                  </div>
                </div>
              ) : (
                <button
                  type="button"
                  className="TeamManage-delete-team-button"
                  disabled={confirming !== null}
                  onClick={() => {
                    setActionError(null);
                    setDeleteNameInput('');
                    setConfirming({ action: 'deleteTeam' });
                  }}
                >
                  팀 삭제
                </button>
              )}
            </section>
          )}
        </main>
      </div>
    </div>
  );
}

export default TeamManage;
