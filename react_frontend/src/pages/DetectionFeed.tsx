import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import TeamSwitcher from '../components/TeamSwitcher';
import DetectionModal, { VERIFICATION_LABEL } from '../components/DetectionModal';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getSpecies, SpeciesResponse } from '../api/species';
import { getRobots, RobotSummaryResponse } from '../api/robot';
import {
  getDetections,
  DetectionSummaryResponse,
  VerificationStatus,
} from '../api/detection';
import { formatConfidence, formatKstTime, formatSpeciesName } from '../utils/format';
import { getPageNumbers } from '../utils/pagination';
import './DetectionFeed.css';

const PAGE_SIZE = 20;
const STATUS_FILTERS: { id: VerificationStatus | ''; label: string }[] = [
  { id: '', label: '전체 상태' },
  { id: 'UNVERIFIED', label: VERIFICATION_LABEL.UNVERIFIED },
  { id: 'VERIFIED', label: VERIFICATION_LABEL.VERIFIED },
  { id: 'CORRECTED', label: VERIFICATION_LABEL.CORRECTED },
  { id: 'FALSE_POSITIVE', label: VERIFICATION_LABEL.FALSE_POSITIVE },
];

function DetectionFeed() {
  const navigate = useNavigate();

  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const [listReloadKey, setListReloadKey] = useState(0);

  const [speciesMap, setSpeciesMap] = useState<Record<string, SpeciesResponse>>({});
  const [observedSpecies, setObservedSpecies] = useState<SpeciesResponse[]>([]);
  const [robots, setRobots] = useState<RobotSummaryResponse[]>([]);

  const [speciesFilter, setSpeciesFilter] = useState('');
  const [robotFilter, setRobotFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState<VerificationStatus | ''>('');
  const [page, setPage] = useState(0);

  const [items, setItems] = useState<DetectionSummaryResponse[]>([]);
  const [totalElements, setTotalElements] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [dataLoading, setDataLoading] = useState(true);
  const [dataError, setDataError] = useState<string | null>(null);

  const [selectedDetection, setSelectedDetection] = useState<DetectionSummaryResponse | null>(
    null
  );

  // 팀 게이트 — 개체 관리와 동일 패턴.
  useEffect(() => {
    let cancelled = false;
    setGateLoading(true);
    setGateError(null);

    getMyTeams()
      .then((teamItems) => {
        if (cancelled) return;
        if (teamItems.length === 0) {
          navigate('/home', { replace: true });
          return;
        }
        setTeams(teamItems);
        setTeamId((current) =>
          current !== null && teamItems.some((team) => team.id === current) ? current : teamItems[0].id
        );
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        setGateError(err instanceof Error ? err.message : '팀 정보를 불러오지 못했습니다.');
      })
      .finally(() => {
        if (!cancelled) setGateLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [navigate, reloadKey, setTeamId]);

  // 종 마스터 전체 — 이름 표시용.
  useEffect(() => {
    let cancelled = false;
    getSpecies()
      .then((speciesItems) => {
        if (cancelled) return;
        const map: Record<string, SpeciesResponse> = {};
        speciesItems.forEach((item) => {
          map[item.species] = item;
        });
        setSpeciesMap(map);
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  // 검수 중 종을 정정해 마스터에 없던 종이 새로 생기면(speciesCreated) 캐시가 낡는다 —
  // DetectionModal이 이 함수를 다시 불러 최신 목록으로 갱신한다.
  const refreshSpeciesMap = () => {
    getSpecies()
      .then((speciesItems) => {
        const map: Record<string, SpeciesResponse> = {};
        speciesItems.forEach((item) => {
          map[item.species] = item;
        });
        setSpeciesMap(map);
      })
      .catch(() => {});
  };

  // 이 팀이 실제로 관측한 종만 — 필터 칩 옵션.
  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    getSpecies({ teamId, observedOnly: true })
      .then((speciesItems) => {
        if (!cancelled) setObservedSpecies(speciesItems);
      })
      .catch(() => {
        if (!cancelled) setObservedSpecies([]);
      });
    return () => {
      cancelled = true;
    };
  }, [teamId]);

  // 로봇 필터 옵션.
  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    getRobots(teamId)
      .then((robotItems) => {
        if (!cancelled) setRobots(robotItems);
      })
      .catch(() => {
        if (!cancelled) setRobots([]);
      });
    return () => {
      cancelled = true;
    };
  }, [teamId]);

  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    setDataLoading(true);
    setDataError(null);

    getDetections({
      teamId,
      species: speciesFilter || undefined,
      robotUid: robotFilter || undefined,
      verificationStatus: statusFilter || undefined,
      // ★ "전체 상태"(statusFilter === '')도 오탐은 뺀다 — Stats·Home의 총 건수와 같은
      // 기준(사람이 오탐이라 지운 걸 세면 검수 기능이 무의미해진다)으로 맞춘 것이다.
      // "오탐"을 직접 골랐을 때만 켠다 — 안 켜면 verificationStatus=FALSE_POSITIVE와
      // "status <> FALSE_POSITIVE" 제외 조건이 서로 상쇄돼 결과가 항상 0건이 된다.
      includeFalsePositive: statusFilter === 'FALSE_POSITIVE',
      page,
      size: PAGE_SIZE,
    })
      .then((res) => {
        if (cancelled) return;
        setItems(res.items);
        setTotalElements(res.totalElements);
        setTotalPages(res.totalPages);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setItems([]);
          setDataError(err instanceof Error ? err.message : '탐지 목록을 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setDataLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, speciesFilter, robotFilter, statusFilter, page, reloadKey, listReloadKey]);

  const refreshAll = () => setReloadKey((key) => key + 1);
  // 모달에서 검수완료/종정정/오탐 처리 후 뒤 목록(배지·종 이름·총 건수)을 최신화한다 —
  // 팀/필터 옵션은 그대로 두고 현재 페이지의 감지 목록만 다시 부른다.
  const refreshList = () => setListReloadKey((key) => key + 1);

  const changeSpeciesFilter = (value: string) => {
    setSpeciesFilter(value);
    setPage(0);
  };

  const changeRobotFilter = (value: string) => {
    setRobotFilter(value);
    setPage(0);
  };

  const changeStatusFilter = (value: VerificationStatus | '') => {
    setStatusFilter(value);
    setPage(0);
  };

  if (gateLoading) {
    return <div className="DetectionFeed-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="DetectionFeed-status">
        <p className="DetectionFeed-status-error">{gateError}</p>
        <div className="DetectionFeed-status-actions">
          <button type="button" className="DetectionFeed-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="DetectionFeed-status-button DetectionFeed-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  const selectedTeam = teams.find((team) => team.id === teamId) ?? null;

  return (
    <div className="DetectionFeed">
      <SideNavBar activeItem="feed" />
      <div className="DetectionFeed-body">
        <TopBar variant="full" />
        <main className="DetectionFeed-content">
          <header className="DetectionFeed-header">
            <div className="DetectionFeed-header-title">
              <h1>전체 탐지 피드</h1>
              {teams.length > 1 ? (
                <TeamSwitcher
                  teams={teams}
                  selectedTeamId={teamId}
                  onSelect={setTeamId}
                  className="DetectionFeed-team-switcher"
                />
              ) : (
                selectedTeam && <span className="DetectionFeed-team-name">{selectedTeam.name}</span>
              )}
            </div>
          </header>

          <section className="DetectionFeed-action-bar">
            <div className="DetectionFeed-filters">
              <span className="DetectionFeed-filters-label">필터:</span>
              <button
                type="button"
                className={`DetectionFeed-chip${speciesFilter === '' ? ' DetectionFeed-chip--active' : ''}`}
                onClick={() => changeSpeciesFilter('')}
              >
                전체 종
              </button>
              {observedSpecies.map((species) => (
                <button
                  key={species.species}
                  type="button"
                  className={`DetectionFeed-chip${
                    speciesFilter === species.species ? ' DetectionFeed-chip--active' : ''
                  }`}
                  onClick={() => changeSpeciesFilter(species.species)}
                >
                  {species.nameKo}
                </button>
              ))}
              <span className="DetectionFeed-filters-divider" />
              {STATUS_FILTERS.map((status) => (
                <button
                  key={status.id || 'all'}
                  type="button"
                  className={`DetectionFeed-chip${
                    statusFilter === status.id ? ' DetectionFeed-chip--active' : ''
                  }`}
                  onClick={() => changeStatusFilter(status.id)}
                >
                  {status.label}
                </button>
              ))}
            </div>

            <select
              className="DetectionFeed-robot-select"
              value={robotFilter}
              onChange={(event) => changeRobotFilter(event.target.value)}
              aria-label="로봇 필터"
            >
              <option value="">전체 로봇</option>
              {robots.map((robot) => (
                <option key={robot.robotUid} value={robot.robotUid}>
                  {robot.name}
                </option>
              ))}
            </select>
          </section>

          {dataError && <p className="DetectionFeed-error">{dataError}</p>}

          {dataLoading ? (
            <p className="DetectionFeed-list-status">불러오는 중...</p>
          ) : items.length === 0 && speciesFilter === '' && robotFilter === '' && statusFilter === '' ? (
            <div className="DetectionFeed-empty">
              <h2>아직 감지 내역이 없습니다</h2>
            </div>
          ) : items.length === 0 ? (
            <p className="DetectionFeed-list-status">조건에 맞는 감지 내역이 없습니다.</p>
          ) : (
            <ul className="DetectionFeed-list">
              {items.map((detection) => (
                <li key={detection.id}>
                  <button
                    type="button"
                    className="DetectionFeed-item"
                    onClick={() => setSelectedDetection(detection)}
                  >
                    <img
                      className="DetectionFeed-thumb"
                      src={detection.imageUrl}
                      alt=""
                      width={80}
                      height={80}
                    />
                    <div className="DetectionFeed-item-body">
                      <div className="DetectionFeed-item-main">
                        <span className="DetectionFeed-item-species">
                          {formatSpeciesName(detection.species, speciesMap)}
                        </span>
                        <span className="DetectionFeed-item-robot">{detection.robotName}</span>
                      </div>
                      <div className="DetectionFeed-item-meta">
                        <span
                          className={`DetectionFeed-item-status DetectionFeed-item-status--${detection.verificationStatus.toLowerCase()}`}
                        >
                          {VERIFICATION_LABEL[detection.verificationStatus]}
                        </span>
                        <span className="DetectionFeed-item-confidence">
                          {formatConfidence(detection.confidence)} 신뢰도
                        </span>
                        <span className="DetectionFeed-item-time">
                          {formatKstTime(detection.detectedAt)}
                        </span>
                      </div>
                    </div>
                  </button>
                </li>
              ))}
            </ul>
          )}

          {totalPages > 1 && (
            <nav className="DetectionFeed-pagination" aria-label="페이지">
              <button type="button" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
                ‹
              </button>
              {getPageNumbers(page + 1, totalPages).map((entry, index) =>
                entry === 'ellipsis' ? (
                  <span key={`ellipsis-${index}`} className="DetectionFeed-pagination-ellipsis">
                    …
                  </span>
                ) : (
                  <button
                    key={entry}
                    type="button"
                    className={entry === page + 1 ? 'DetectionFeed-pagination-page--active' : undefined}
                    onClick={() => setPage(entry - 1)}
                  >
                    {entry}
                  </button>
                )
              )}
              <button
                type="button"
                disabled={page + 1 >= totalPages}
                onClick={() => setPage((p) => p + 1)}
              >
                ›
              </button>
            </nav>
          )}

          {totalElements > 0 && (
            // ★ 이 목록은 원본 행(트랙) 단위로 한 줄씩 보여준다 — countBy가 COUNT(*)라
            // 관측(encounter) 수보다 많다(한 마리가 여러 트랙으로 쪼개짐, CLAUDE.md 실측
            // 2.24배). 개요·통계 페이지의 "관측 수"와 숫자가 다른 게 정상이라 라벨로 구분한다.
            <p className="DetectionFeed-total">
              총 {totalElements.toLocaleString('ko-KR')}건(트랙 수)
            </p>
          )}
        </main>
      </div>

      {selectedDetection && teamId !== null && (
        <DetectionModal
          summary={selectedDetection}
          speciesMap={speciesMap}
          teamId={teamId}
          onClose={() => setSelectedDetection(null)}
          onSpeciesCreated={refreshSpeciesMap}
          onVerified={refreshList}
        />
      )}
    </div>
  );
}

export default DetectionFeed;
