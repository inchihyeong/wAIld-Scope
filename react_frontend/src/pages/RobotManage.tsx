import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import RobotVideoPlayer from '../components/RobotVideoPlayer';
import TeamSwitcher from '../components/TeamSwitcher';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import {
  getRobots,
  getRobotDevices,
  getRobotStatuses,
  RobotSummaryResponse,
  RobotDeviceResponse,
  RobotStatusResponse,
  MotionState,
} from '../api/robot';
import { getDetectionCount } from '../api/detection';
import { formatKstTime } from '../utils/format';
import './RobotManage.css';

// docs/CORE_AI_GOLD_API_HANDOFF.md 2.4 — Gold 연동 표시용 라벨. 사이드바 상태 배지에 쓴다.
const MOTION_LABEL: Record<MotionState, string> = {
  STOPPED: '정지',
  MOVING: '주행 중',
  TURNING: '회전 중',
  UNKNOWN: '알 수 없음',
};

function RobotManage() {
  const navigate = useNavigate();

  // 게이트 — TeamManage와 동일 패턴: teamId가 선택된 팀이고, 이름은 teams에서 파생시킨다.
  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);

  const [robots, setRobots] = useState<RobotSummaryResponse[]>([]);
  const [robotsLoading, setRobotsLoading] = useState(true);
  const [robotsError, setRobotsError] = useState<string | null>(null);
  const [selectedRobotUid, setSelectedRobotUid] = useState<string | null>(null);

  // 사이드바 목록 전체에서 "실제 디바이스가 붙은 적 있는 로봇"을 한눈에 구분하기 위한 맵.
  // robotUid -> devices. 값이 빈 배열이면 더미(한 번도 토큰을 받아간 적 없음, RobotDeviceService
  // 주석 참고), undefined면 아직 조회 중.
  const [deviceStatusByRobot, setDeviceStatusByRobot] = useState<
    Record<string, RobotDeviceResponse[]>
  >({});

  // robots_devices는 LiveKit 장치 토큰(영상·조종)을 한 번이라도 받아 간 적이 있는지만
  // 본다 — 감지(AI 탐지) 수신은 deviceId 기준 SQS 경로라 완전히 별개다. 그래서 실제로
  // 동물을 감지해 온 로봇이라도 영상을 한 번도 안 열어 봤으면 devices가 비어 "더미"로
  // 잘못 보인다. 감지 이력이 있으면(전체 기간 count > 0) 그 자체로 "실제 로봇"이라는
  // 더 강한 증거이므로, 아래 hasPi 판정에 이 값을 함께 쓴다.
  const [detectionCountByRobot, setDetectionCountByRobot] = useState<Record<string, number>>({});

  // 사이드바 상태 배지(주행 중/충전 중/장애)용 — 팀 전체 로봇의 "지금" 운영 상태.
  const [robotStatuses, setRobotStatuses] = useState<Record<string, RobotStatusResponse>>({});

  const [reloadKey, setReloadKey] = useState(0);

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
        // 더 이상 목록에 없을 때만 가장 먼저 합류한 팀으로 되돌린다.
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
    setRobotsLoading(true);
    setRobotsError(null);

    getRobots(teamId)
      .then((items) => {
        if (cancelled) return;
        setRobots(items);
        // 선택된 로봇을 유지한다. 최초 진입이거나 목록에서 사라졌을 때만 첫 로봇으로 되돌린다.
        setSelectedRobotUid((current) =>
          current !== null && items.some((robot) => robot.robotUid === current)
            ? current
            : (items[0]?.robotUid ?? null)
        );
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

  // 사이드바 목록 전체의 디바이스 연결 여부 — "더미로 등록만 하고 실제 로봇을 안 붙인 것"과
  // "PI가 한 번이라도 토큰을 받아간 것"을 목록에서 바로 구분하기 위해 로봇마다 병렬로 조회한다.
  useEffect(() => {
    if (robots.length === 0) return;
    let cancelled = false;

    Promise.allSettled(robots.map((robot) => getRobotDevices(robot.robotUid))).then((results) => {
      if (cancelled) return;
      setDeviceStatusByRobot((current) => {
        const next = { ...current };
        results.forEach((result, index) => {
          if (result.status === 'fulfilled') {
            next[robots[index].robotUid] = result.value;
          }
        });
        return next;
      });
    });

    return () => {
      cancelled = true;
    };
  }, [robots]);

  // 로봇별 전체 기간 감지 건수 — devices가 비어도 실제로 동물을 감지해 온 로봇이면
  // "더미"가 아니라 "실제 로봇"으로 봐야 한다(위 detectionCountByRobot 선언부 참고).
  useEffect(() => {
    if (teamId === null || robots.length === 0) return;
    let cancelled = false;

    Promise.allSettled(
      robots.map((robot) => getDetectionCount({ teamId, robotUid: robot.robotUid }))
    ).then((results) => {
      if (cancelled) return;
      setDetectionCountByRobot((current) => {
        const next = { ...current };
        results.forEach((result, index) => {
          if (result.status === 'fulfilled') {
            next[robots[index].robotUid] = result.value;
          }
        });
        return next;
      });
    });

    return () => {
      cancelled = true;
    };
  }, [teamId, robots]);

  // 팀 전체 로봇의 "지금" 운영 상태 — 사이드바 뱃지용. 로봇별 요청이 아니라 팀
  // 단위 한 번으로 받는다(GET /api/v1/robots/status?teamId=).
  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;

    getRobotStatuses(teamId)
      .then((res) => {
        if (cancelled) return;
        const map: Record<string, RobotStatusResponse> = {};
        res.items.forEach((item) => {
          map[item.robotUid] = item;
        });
        setRobotStatuses(map);
      })
      .catch(() => {
        if (!cancelled) setRobotStatuses({});
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, reloadKey]);

  const refreshAll = () => setReloadKey((key) => key + 1);

  if (gateLoading) {
    return <div className="RobotManage-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="RobotManage-status">
        <p className="RobotManage-status-error">{gateError}</p>
        <div className="RobotManage-status-actions">
          <button type="button" className="RobotManage-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="RobotManage-status-button RobotManage-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  const selectedRobot = robots.find((robot) => robot.robotUid === selectedRobotUid) ?? null;

  return (
    <div className="RobotManage">
      <SideNavBar activeItem="robots" onRobotCreated={refreshAll} />
      <div className="RobotManage-body">
        <TopBar variant="full" />
        <main className="RobotManage-content">
          <header className="RobotManage-header">
            <h1>실시간 주행</h1>
            <span className="RobotManage-live-tag">LIVE MONITORING</span>
            {teams.length > 1 ? (
              <TeamSwitcher
                teams={teams}
                selectedTeamId={teamId}
                onSelect={setTeamId}
                className="RobotManage-team-switcher"
              />
            ) : (
              teams[0] && <span className="RobotManage-team-name">{teams[0].name}</span>
            )}
          </header>

          <div className="RobotManage-layout">
            <aside className="RobotManage-sidebar">
              <div className="RobotManage-sidebar-header">
                <h2>배치된 유닛</h2>
                <span className="RobotManage-sidebar-count">{robots.length}</span>
              </div>
              <div className="RobotManage-sidebar-list">
                {robotsLoading ? (
                  <p className="RobotManage-sidebar-empty">불러오는 중...</p>
                ) : robotsError ? (
                  <p className="RobotManage-sidebar-empty RobotManage-sidebar-empty--error">
                    {robotsError}
                  </p>
                ) : robots.length === 0 ? (
                  <p className="RobotManage-sidebar-empty">등록된 로봇이 없습니다.</p>
                ) : (
                  robots.map((robot) => {
                    const robotDevices = deviceStatusByRobot[robot.robotUid];
                    const hasPi = robotDevices?.some((device) => device.deviceType === 'PI') ?? false;
                    // 영상 장치(PI)를 한 번도 안 열어 봤어도 실제 감지 이력이 있으면
                    // "더미"가 아니라 실제 로봇이다 — 감지 수신은 별개 경로라 devices에 안 잡힌다.
                    const hasDetections = (detectionCountByRobot[robot.robotUid] ?? 0) > 0;
                    const isReal = hasPi || hasDetections;

                    return (
                      <button
                        key={robot.robotUid}
                        type="button"
                        className={`RobotManage-robot-item${
                          robot.robotUid === selectedRobotUid ? ' RobotManage-robot-item--active' : ''
                        }`}
                        onClick={() => setSelectedRobotUid(robot.robotUid)}
                      >
                        <div className="RobotManage-robot-item-row">
                          <span className="RobotManage-robot-item-name">{robot.name}</span>
                          {robotDevices && (
                            <span
                              className={`RobotManage-robot-item-device${
                                isReal
                                  ? ' RobotManage-robot-item-device--connected'
                                  : ' RobotManage-robot-item-device--dummy'
                              }`}
                            >
                              {isReal
                                ? '● 실제 로봇'
                                : robotDevices.length === 0
                                  ? '○ 미연결(더미)'
                                  : '○ 영상 불가(JETSON만)'}
                            </span>
                          )}
                        </div>
                        <div className="RobotManage-robot-item-row">
                          <span className="RobotManage-robot-item-status">
                            최근 접속 {formatKstTime(robot.lastSeenAt)}
                          </span>
                          {robot.batteryLevel !== null && (
                            <span className="RobotManage-robot-item-battery">
                              {robot.batteryLevel}%
                            </span>
                          )}
                        </div>
                        {robotStatuses[robot.robotUid] && (
                          <div className="RobotManage-robot-item-row">
                            <span className="RobotManage-robot-item-motion">
                              {MOTION_LABEL[robotStatuses[robot.robotUid].motionState ?? 'UNKNOWN']}
                              {robotStatuses[robot.robotUid].charging ? ' · 충전 중' : ''}
                            </span>
                            {(robotStatuses[robot.robotUid].openFaultCount ?? 0) > 0 && (
                              <span className="RobotManage-robot-item-fault-badge">
                                ⚠ 장애 {robotStatuses[robot.robotUid].openFaultCount}
                              </span>
                            )}
                          </div>
                        )}
                      </button>
                    );
                  })
                )}
              </div>
            </aside>

            <section className="RobotManage-main">
              {selectedRobot ? (
                <RobotVideoPlayer
                  key={selectedRobot.robotUid}
                  robotUid={selectedRobot.robotUid}
                  robotName={selectedRobot.name}
                />
              ) : (
                <p className="RobotManage-panel-empty">선택된 로봇이 없습니다.</p>
              )}
            </section>
          </div>
        </main>
      </div>
    </div>
  );
}

export default RobotManage;
