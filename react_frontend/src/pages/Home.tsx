import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import DetectionModal from '../components/DetectionModal';
import TeamSwitcher from '../components/TeamSwitcher';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getDashboardSummary, DashboardSummaryResponse } from '../api/dashboard';
import { getRobots, RobotSummaryResponse } from '../api/robot';
import {
  getRecentDetections,
  getDetections,
  getDetectionCount,
  DetectionSummaryResponse,
} from '../api/detection';
import { getStatsSummary, StatsSummaryResponse } from '../api/stats';
import { getSpecies, SpeciesResponse } from '../api/species';
import { getLast7DaysRange } from '../utils/period';
import WeeklyTrendChart, { WeeklyTrendSpeciesMeta } from '../components/charts/WeeklyTrendChart';
import DetectionHeatmapPreview from '../components/DetectionHeatmapPreview';
import { getSpeciesColor } from '../utils/speciesColor';
import {
  formatCount,
  formatKstTime,
  formatConfidence,
  formatSpeciesName,
  EMPTY_TEXT,
} from '../utils/format';
import robotStandby from '../assets/home/robot-standby.jpg';
import createTeamIcon from '../assets/team-setup/create-team-icon.svg';
import joinTeamIcon from '../assets/team-setup/join-team-icon.svg';
import proceedArrow from '../assets/team-setup/proceed-arrow.svg';
import './Home.css';

// 대시보드 최근 감지 피드 카드 개수.
const RECENT_DETECTION_SIZE = 4;

// "주간 탐지 추이" 막대의 종별 색 분리용 — 하루 건수를 종별로 나눈 것.
// /stats/summary의 trend는 날짜별 총 건수만 주고 종 구분이 없어서, 원본 감지 목록을
// 따로 받아 날짜×종으로 직접 집계해야 한다(아래 데이터 로딩 참고).
interface WeeklyBreakdownPoint {
  date: string;
  counts: Record<string, number>;
}

function Home() {
  const navigate = useNavigate();

  // 1단계 — 팀 목록. 이 호출만 페이지 전체의 성공/실패를 가른다.
  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId: selectedTeamId, setTeamId: setSelectedTeamId } = useSelectedTeam();
  const [teamsLoading, setTeamsLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  // 2단계 — 팀이 정해진 뒤의 대시보드 데이터. 실패해도 페이지는 살고 해당 영역만 빈다.
  const [summary, setSummary] = useState<DashboardSummaryResponse | null>(null);
  const [robots, setRobots] = useState<RobotSummaryResponse[]>([]);
  const [detections, setDetections] = useState<DetectionSummaryResponse[]>([]);
  const [weeklyTrend, setWeeklyTrend] = useState<StatsSummaryResponse['trend']>([]);
  const [weeklyBreakdown, setWeeklyBreakdown] = useState<WeeklyBreakdownPoint[]>([]);
  // 주간 총합 내림차순 종 코드 목록 — 막대 쌓기·범례 순서를 이걸로 고정한다.
  // (주간 원본 감지 목록에서 집계하므로 "주간 탐지 추이"에 나타나는 종은 최근 7일에
  // 한정된다 — KPI "관측 종 수"(summary.speciesCount, 전체 기간)와는 다를 수 있다.)
  const [weeklySpeciesOrder, setWeeklySpeciesOrder] = useState<string[]>([]);
  // KPI③ "총 관측 수" — "미지정 감지"를 대체한 지표. 전체 피드(DetectionFeed) 하단의
  // "총 N건"과 같은 숫자가 나오도록, 그 화면의 기본(필터 없음) 조회와 완전히 같은 조건으로
  // getDetectionCount를 부른다 — species/robotUid/from/to 없음(전체 기간), 상태 필터도
  // 없어 DetectionFeed의 기본 "전체 상태"와 동일하게 includeFalsePositive: true.
  // (Stats.tsx의 "관측 수"·encounter 기준 detectionCount와는 값이 다르다 — 트랙(원본 행)
  // 수라 항상 더 크다. 여기서는 의도적으로 그 트랙 수를 보여준다.)
  const [totalObservationCount, setTotalObservationCount] = useState<number | null>(null);
  const [dataLoading, setDataLoading] = useState(false);

  // 종 마스터(API_SPEC 0.8) — 팀과 무관하고 거의 안 바뀌므로 앱에서 한 번만 받아 캐시한다.
  // 감지 응답에는 species 코드만 오고, 표시용 한글 이름은 이 맵에서 찾는다.
  const [speciesMap, setSpeciesMap] = useState<Record<string, SpeciesResponse>>({});

  // 최근 탐지 피드에서 클릭한 항목 — 있으면 상세 팝업을 띄운다.
  const [selectedDetection, setSelectedDetection] = useState<DetectionSummaryResponse | null>(
    null
  );

  // 재시도 버튼용. 값이 바뀌면 두 이펙트가 다시 돈다.
  const [reloadKey, setReloadKey] = useState(0);

  useEffect(() => {
    let cancelled = false;

    getSpecies()
      .then((items) => {
        if (cancelled) return;
        const map: Record<string, SpeciesResponse> = {};
        items.forEach((item) => {
          map[item.species] = item;
        });
        setSpeciesMap(map);
      })
      .catch(() => {
        // 마스터가 없어도 종 코드를 그대로 보여주면 되니 페이지를 막지 않는다(utils/format formatSpeciesName).
      });

    return () => {
      cancelled = true;
    };
  }, []);

  // 검수 중 종을 정정해 마스터에 없던 종이 새로 생기면(speciesCreated) 캐시가 낡는다 —
  // DetectionModal이 이 함수를 다시 불러 최신 목록으로 갱신한다.
  const refreshSpeciesMap = () => {
    getSpecies()
      .then((items) => {
        const map: Record<string, SpeciesResponse> = {};
        items.forEach((item) => {
          map[item.species] = item;
        });
        setSpeciesMap(map);
      })
      .catch(() => {});
  };

  useEffect(() => {
    // StrictMode는 개발 모드에서 이 이펙트를 두 번 실행한다. GET이라 서버에 부작용이 없고,
    // state를 append가 아니라 set 하므로 중복도 남지 않는다. cancelled 플래그는
    // 언마운트/재실행 이후의 setState(낡은 값 덮어쓰기)를 막는 용도다.
    let cancelled = false;

    setTeamsLoading(true);
    setError(null);

    getMyTeams()
      .then((items) => {
        if (cancelled) return;
        setTeams(items);
        // 새로고침(reloadKey)에서는 선택된 팀을 유지한다. 최초 진입이거나 선택된 팀이
        // 더 이상 목록에 없을 때만 가장 먼저 합류한 팀으로 되돌린다(서버가 joined_at
        // 오름차순으로 주므로 items[0]이 그 팀이다).
        setSelectedTeamId((current) =>
          current !== null && items.some((team) => team.id === current)
            ? current
            : (items[0]?.id ?? null)
        );
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        setError(err instanceof Error ? err.message : '팀 정보를 불러오지 못했습니다.');
        setTeams([]);
        setSelectedTeamId(null);
      })
      .finally(() => {
        if (cancelled) return;
        setTeamsLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [reloadKey, setSelectedTeamId]);

  useEffect(() => {
    // 팀이 없으면(팀 없음 화면) 2차 호출을 아예 보내지 않는다. teamId 없이 부르면 에러다.
    if (selectedTeamId === null) {
      setSummary(null);
      setRobots([]);
      setDetections([]);
      setWeeklyTrend([]);
      setWeeklyBreakdown([]);
      setTotalObservationCount(null);
      setDataLoading(false);
      return;
    }

    let cancelled = false;
    const teamId = selectedTeamId;
    const weekRange = getLast7DaysRange();

    setDataLoading(true);

    // 여섯 요청은 서로 독립이다. all이 아니라 allSettled인 것이 핵심 —
    // /dashboard·/detections는 아직 백엔드 미구현이라 실제로 rejected가 온다.
    // 하나가 죽어도 나머지 섹션은 정상으로 그려야 한다.
    //
    // getDetections(다섯 번째)는 "주간 탐지 추이" 막대를 개체 지정 여부로 색칠하기 위한
    // 원본 목록이다. /stats/summary의 trend는 날짜별 "총 건수"만 주고 individualId가
    // 없어서, 색 분리를 하려면 원본 감지 목록을 따로 받아 날짜별로 직접 집계해야 한다.
    // /detections는 (trend와 달리) from/to를 생략하면 전체 기간이 되어버리므로
    // getLast7DaysRange()로 같은 길이의 기간을 명시한다.
    //
    // 마지막(getDetectionCount)은 KPI③ "총 관측 수" 전용이다. DetectionFeed·Stats와 같은
    // 숫자를 보여주려고 species/robotUid/from/to 없음 + 오탐 제외(includeFalsePositive
    // 생략 = false 기본값)로 통일한다 — 사람이 오탐이라 지운 걸 KPI에 세면 검수 기능이
    // 무의미해진다는 통계 페이지 원칙과 같다.
    Promise.allSettled([
      getDashboardSummary(teamId),
      getRobots(teamId),
      getRecentDetections(teamId, RECENT_DETECTION_SIZE),
      getStatsSummary(teamId),
      getDetections({ teamId, from: weekRange.from, to: weekRange.to, size: 500 }),
      getDetectionCount({ teamId }),
    ]).then(([summaryResult, robotsResult, detectionsResult, statsResult, weekDetectionsResult, totalCountResult]) => {
      if (cancelled) return;

      setSummary(summaryResult.status === 'fulfilled' ? summaryResult.value : null);
      setRobots(robotsResult.status === 'fulfilled' ? robotsResult.value : []);
      setDetections(
        detectionsResult.status === 'fulfilled' ? detectionsResult.value : []
      );
      setTotalObservationCount(totalCountResult.status === 'fulfilled' ? totalCountResult.value : null);

      // 기간을 안 주면 서버 기본값이 최근 7일이라(StatsPeriod.DEFAULT_DAYS) 이 trend가
      // 곧 "주간 탐지 추이"의 날짜·총 건수 축이다 — 별도 주간 집계 API가 없다.
      const trend = statsResult.status === 'fulfilled' ? statsResult.value.trend : [];
      setWeeklyTrend(trend);

      if (weekDetectionsResult.status === 'fulfilled') {
        const byDate = new Map<string, Record<string, number>>();
        const totalsBySpecies = new Map<string, number>();

        weekDetectionsResult.value.items.forEach((item) => {
          // KST 달력 날짜로 묶는다 — trend의 date도 같은 기준(0.2b·5.5 tz)이다.
          const dateKey = new Date(item.detectedAt).toLocaleDateString('en-CA', {
            timeZone: 'Asia/Seoul',
          });
          const bucket = byDate.get(dateKey) ?? {};
          bucket[item.species] = (bucket[item.species] ?? 0) + 1;
          byDate.set(dateKey, bucket);
          totalsBySpecies.set(item.species, (totalsBySpecies.get(item.species) ?? 0) + 1);
        });

        setWeeklyBreakdown(
          trend.map((point) => ({ date: point.date, counts: byDate.get(point.date) ?? {} }))
        );
        // 막대 쌓기·범례 순서 — 종별 분포와 같은 관례로 주간 총합 내림차순.
        setWeeklySpeciesOrder(
          Array.from(totalsBySpecies.entries())
            .sort((a, b) => b[1] - a[1])
            .map(([species]) => species)
        );
      } else {
        // 원본 목록을 못 받아도 trend의 총 건수는 있으니, 종 분리 없이 단일 막대로
        // 최소한 막대 높이(총량)는 정확하게 보여준다.
        setWeeklyBreakdown(
          trend.map((point) => {
            const counts: Record<string, number> = {};
            if (point.count > 0) counts.unknown = point.count;
            return { date: point.date, counts };
          })
        );
        setWeeklySpeciesOrder(trend.some((point) => point.count > 0) ? ['unknown'] : []);
      }

      setDataLoading(false);
    });

    return () => {
      cancelled = true;
    };
  }, [selectedTeamId, reloadKey]);

  // 팀 객체는 파생시킨다. state로 이중 보관하면 teams와 어긋난다.
  const selectedTeam = teams.find((team) => team.id === selectedTeamId) ?? null;

  const handleRetry = () => {
    setReloadKey((key) => key + 1);
  };

  if (teamsLoading) {
    return (
      <div className="Home-status">
        <p>불러오는 중...</p>
      </div>
    );
  }

  if (error) {
    return (
      <div className="Home-status">
        <p className="Home-status-error">{error}</p>
        <div className="Home-status-actions">
          <button type="button" className="Home-status-button" onClick={handleRetry}>
            다시 시도
          </button>
          <button
            type="button"
            className="Home-status-button Home-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  // 팀 없음 변형 — GET /teams가 빈 배열.
  if (!selectedTeam) {
    return (
      <div className="Home">
        <SideNavBar activeItem="overview" hasTeam={false} />
        <div className="Home-body">
          <TopBar variant="minimal" breadcrumb="WORKSPACE / OVERVIEW" />
          <main className="Home-empty">
            <div className="Home-empty-illustration-wrap">
              <span className="Home-empty-ring Home-empty-ring--1" aria-hidden="true" />
              <span className="Home-empty-ring Home-empty-ring--2" aria-hidden="true" />
              <img className="Home-empty-illustration" src={robotStandby} alt="" />
            </div>

            <h1 className="Home-empty-heading">아직 소속된 팀이 없습니다.</h1>
            <p className="Home-empty-sub">
              야생동물 조사를 시작하려면 새 팀을 생성하거나 기존 팀에 합류해야 합니다.
              시스템에 연결하여 실시간 모니터링을 준비하세요.
            </p>

            <div className="Home-cta-grid">
              <button
                type="button"
                className="Home-cta-card"
                onClick={() => navigate('/team-setup/create')}
              >
                <span className="Home-cta-icon">
                  <img src={createTeamIcon} alt="" width={28} height={19} />
                </span>
                <h2>새 팀 생성하기</h2>
                <p>
                  새로운 연구 프로젝트를 시작하고 팀원을 초대하세요. 관리자 권한으로
                  시스템을 설정합니다.
                </p>
                <span className="Home-cta-proceed">
                  시작하기
                  <img src={proceedArrow} alt="" width={11} height={11} />
                </span>
              </button>

              <button
                type="button"
                className="Home-cta-card Home-cta-card--secondary"
                onClick={() => navigate('/team-setup/join')}
              >
                <span className="Home-cta-icon">
                  <img src={joinTeamIcon} alt="" width={26} height={19} />
                </span>
                <h2>기존 팀 합류하기</h2>
                <p>
                  초대 코드를 입력하여 이미 진행 중인 팀에 참여하세요. 연구 데이터에
                  즉시 접근할 수 있습니다.
                </p>
                <span className="Home-cta-proceed">
                  코드 입력
                  <img src={proceedArrow} alt="" width={11} height={11} />
                </span>
              </button>
            </div>
          </main>
        </div>
      </div>
    );
  }

  // 대시보드 변형 — 팀이 있다.
  return (
    <div className="Home">
      <SideNavBar activeItem="overview" />
      <div className="Home-body">
        <TopBar variant="full" />
        <main className="Home-dashboard">
          <section className="Home-team-header">
            <div className="Home-team-header-main">
              {teams.length > 1 ? (
                <TeamSwitcher
                  teams={teams}
                  selectedTeamId={selectedTeamId}
                  onSelect={setSelectedTeamId}
                  className="Home-team-switcher"
                />
              ) : (
                <h1 className="Home-team-name">{selectedTeam.name}</h1>
              )}
              <div className="Home-team-header-meta">
                <span className="Home-role-badge">{selectedTeam.myRole}</span>
                {selectedTeam.description && (
                  <span className="Home-team-description">{selectedTeam.description}</span>
                )}
              </div>
            </div>

            <div className="Home-team-header-stats">
              <div className="Home-stat">
                <span className="Home-stat-label">참여 인원</span>
                <span className="Home-stat-value">
                  {formatCount(selectedTeam.memberCount)}명
                </span>
              </div>
              <div className="Home-stat">
                <span className="Home-stat-label">등록 로봇</span>
                <span className="Home-stat-value">
                  {formatCount(selectedTeam.robotCount)}대
                </span>
              </div>
            </div>

            <button
              type="button"
              className="Home-team-manage-button"
              onClick={() => navigate('/team-manage')}
            >
              팀 관리
            </button>
          </section>

          <section className="Home-kpis">
            <div className="Home-kpi">
              <span className="Home-kpi-label">오늘 감지</span>
              <strong className="Home-kpi-value">
                {formatCount(summary?.todayDetectionCount)}
              </strong>
            </div>
            <div className="Home-kpi">
              <span className="Home-kpi-label">관측 종 수</span>
              <strong className="Home-kpi-value">{formatCount(summary?.speciesCount)}</strong>
            </div>
            <div className="Home-kpi">
              <span className="Home-kpi-label">총 관측 수</span>
              <strong className="Home-kpi-value">{formatCount(totalObservationCount)}</strong>
            </div>
          </section>

          <section className="Home-panels">
            <div className="Home-panel">
              <h2 className="Home-panel-title">주간 탐지 히트맵</h2>
              <DetectionHeatmapPreview teamId={selectedTeam.id} />
            </div>
            <div className="Home-panel">
              <h2 className="Home-panel-title">주간 탐지 추이</h2>
              {dataLoading ? (
                <div className="Home-panel-placeholder">불러오는 중...</div>
              ) : weeklyTrend.length === 0 ? (
                <div className="Home-panel-placeholder">집계할 감지 데이터가 아직 없습니다.</div>
              ) : (
                <div className="Home-trend-chart-wrap">
                  <WeeklyTrendChart
                    items={weeklyBreakdown}
                    species={weeklySpeciesOrder.map(
                      (code, index): WeeklyTrendSpeciesMeta => ({
                        code,
                        label: formatSpeciesName(code, speciesMap),
                        color: getSpeciesColor(speciesMap[code]?.colorHex, index),
                      })
                    )}
                  />
                </div>
              )}
            </div>
          </section>

          <section className="Home-panel Home-panel--wide">
            <h2 className="Home-panel-title">로봇</h2>
            {dataLoading ? (
              <p className="Home-panel-empty">불러오는 중...</p>
            ) : robots.length === 0 ? (
              <p className="Home-panel-empty">등록된 로봇이 없습니다.</p>
            ) : (
              <ul className="Home-robot-list">
                {robots.map((robot) => (
                  <li key={robot.robotUid} className="Home-robot">
                    <span className="Home-robot-name" title={robot.name}>
                      {robot.name}
                    </span>
                    <span className="Home-robot-status">
                      최근 접속 {formatKstTime(robot.lastSeenAt)}
                    </span>
                    <span className="Home-robot-battery">
                      {robot.batteryLevel === null
                        ? EMPTY_TEXT
                        : `${formatCount(robot.batteryLevel)}%`}
                    </span>
                    {robot.occupiedBy && (
                      <span className="Home-robot-occupied">{robot.occupiedBy} 조종 중</span>
                    )}
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section className="Home-panel Home-panel--wide">
            <h2 className="Home-panel-title">최근 탐지 피드</h2>
            {dataLoading ? (
              <p className="Home-panel-empty">불러오는 중...</p>
            ) : detections.length === 0 ? (
              <p className="Home-panel-empty">아직 감지 내역이 없습니다.</p>
            ) : (
              <ul className="Home-feed-list">
                {detections.map((detection) => (
                  <li key={detection.id}>
                    <button
                      type="button"
                      className="Home-feed-item"
                      onClick={() => setSelectedDetection(detection)}
                    >
                      <img
                        className="Home-feed-thumb"
                        src={detection.imageUrl}
                        alt=""
                        width={80}
                        height={80}
                      />
                      <div className="Home-feed-body">
                        <div className="Home-feed-main">
                          <span className="Home-feed-species">
                            {formatSpeciesName(detection.species, speciesMap)}
                          </span>
                          <span className="Home-feed-robot">{detection.robotName}</span>
                        </div>
                        <div className="Home-feed-meta">
                          <span className="Home-feed-confidence">
                            {formatConfidence(detection.confidence)} 신뢰도
                          </span>
                          <span className="Home-feed-time">
                            {formatKstTime(detection.detectedAt)}
                          </span>
                        </div>
                      </div>
                    </button>
                  </li>
                ))}
              </ul>
            )}
            <button
              type="button"
              className="Home-feed-more"
              onClick={() => navigate('/detections')}
            >
              전체 피드 보기
            </button>
          </section>
        </main>
      </div>

      {selectedDetection && (
        <DetectionModal
          summary={selectedDetection}
          speciesMap={speciesMap}
          teamId={selectedTeam.id}
          onClose={() => setSelectedDetection(null)}
          onSpeciesCreated={refreshSpeciesMap}
        />
      )}
    </div>
  );
}

export default Home;
