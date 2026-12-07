import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import TeamSwitcher from '../components/TeamSwitcher';
import Sparkline from '../components/charts/Sparkline';
import RadialGauge from '../components/charts/RadialGauge';
import HourlyChart from '../components/charts/HourlyChart';
import DonutChart from '../components/charts/DonutChart';
import StackedBar from '../components/charts/StackedBar';
import HorizontalBarList from '../components/charts/HorizontalBarList';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getRobots, RobotSummaryResponse } from '../api/robot';
import { getSpecies, SpeciesResponse } from '../api/species';
import {
  getStatsSummary,
  getStatsHourly,
  getStatsSpecies,
  StatsSummaryResponse,
  StatsHourlyResponse,
  StatsSpeciesResponse,
} from '../api/stats';
import { getDetectionCount, exportDetections, VerificationStatus } from '../api/detection';
import {
  PERIOD_PRESETS,
  PeriodPreset,
  CustomDateRange,
  getPeriodRange,
  formatPeriodRange,
  getCustomPeriodRange,
  formatCustomPeriodRange,
} from '../utils/period';
import { getMoonPhase } from '../utils/moon';
import { formatCount, formatConfidence, formatSpeciesName, EMPTY_TEXT } from '../utils/format';
import { getSpeciesColor } from '../utils/speciesColor';
import './Stats.css';

const TZ = 'Asia/Seoul';

// Figma상 배지류(증감률·최다종 비율)는 소수 1자리로 보여준다 — 게이지·검수율 같은
// 큰 숫자는 utils/format의 formatConfidence(정수)를 그대로 쓰고, 이 작은 배지들만 다르다.
function formatPercent1(value: number): string {
  return `${(value * 100).toFixed(1)}%`;
}

const VERIFICATION_META: { status: VerificationStatus; label: string; color: string }[] = [
  { status: 'UNVERIFIED', label: '미검수', color: 'var(--bento-border-strong)' },
  { status: 'VERIFIED', label: '검수완료', color: 'var(--bento-accent)' },
  { status: 'CORRECTED', label: '종 정정', color: '#1967d2' },
  { status: 'FALSE_POSITIVE', label: '오탐', color: '#a7344c' },
];

interface VerificationCounts {
  UNVERIFIED: number;
  VERIFIED: number;
  CORRECTED: number;
  FALSE_POSITIVE: number;
}

interface ConfidenceCounts {
  high: number;
  mid: number;
  low: number;
}

interface RobotCount {
  label: string;
  value: number;
}

// 프리셋 버튼 + "직접 입력" 둘 다 이 필터 바에서 다루므로 프리셋 타입을 그대로 넓힌다.
type StatsPeriod = PeriodPreset | 'custom';

function resolveRange(preset: StatsPeriod, customRange: CustomDateRange | null): { from?: string; to?: string } {
  if (preset === 'custom') {
    return customRange ? getCustomPeriodRange(customRange) : {};
  }
  return getPeriodRange(preset);
}

function resolveRangeLabel(preset: StatsPeriod, customRange: CustomDateRange | null): string {
  if (preset === 'custom') {
    return customRange ? formatCustomPeriodRange(customRange) : '기간을 선택하세요';
  }
  return formatPeriodRange(preset);
}

function Stats() {
  const navigate = useNavigate();

  // 게이트 — 다른 화면과 동일 패턴.
  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);

  // 필터 바
  const [preset, setPreset] = useState<StatsPeriod>('all');
  const [customRange, setCustomRange] = useState<CustomDateRange | null>(null);
  const [rangePickerOpen, setRangePickerOpen] = useState(false);
  const [draftFrom, setDraftFrom] = useState('');
  const [draftTo, setDraftTo] = useState('');
  const rangePickerRef = useRef<HTMLDivElement>(null);
  const [speciesFilter, setSpeciesFilter] = useState('');

  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState<string | null>(null);

  // 날짜 범위는 프리셋이든 직접 입력이든 여기 한 곳에서만 계산한다.
  const { from, to } = resolveRange(preset, customRange);
  const moonPhase = getMoonPhase();

  // 종 마스터 전체(이름·학명·색상용) + 이 팀이 관측한 종만(필터 옵션용)
  const [speciesMap, setSpeciesMap] = useState<Record<string, SpeciesResponse>>({});
  const [observedSpecies, setObservedSpecies] = useState<SpeciesResponse[]>([]);

  // 로봇별 비교 섹션의 라벨·robotUid 출처
  const [robots, setRobots] = useState<RobotSummaryResponse[]>([]);

  const [summary, setSummary] = useState<StatsSummaryResponse | null>(null);
  const [hourly, setHourly] = useState<StatsHourlyResponse | null>(null);
  const [speciesDist, setSpeciesDist] = useState<StatsSpeciesResponse | null>(null);
  const [verificationCounts, setVerificationCounts] = useState<VerificationCounts | null>(null);
  const [confidenceCounts, setConfidenceCounts] = useState<ConfidenceCounts | null>(null);
  const [robotCounts, setRobotCounts] = useState<RobotCount[]>([]);

  // KPI① "총 감지 건수"에 트랙 수(COUNT(*), 원본 행 — DetectionFeed 하단 총 건수와 동일
  // 정의)를 보여주기 위한 값. summary.trackCount는 종 필터를 못 받아 팀 전체 값만 주므로,
  // getDetectionCount(species 포함)로 따로 받는다 — species가 없으면 이 호출 자체가 팀
  // 전체 트랙 수와 같아서 필터 유무에 상관없이 이 값 하나로 통일해 쓸 수 있다.
  const [totalTrackCount, setTotalTrackCount] = useState<number | null>(null);

  const [dataLoading, setDataLoading] = useState(false);
  const [dataError, setDataError] = useState<string | null>(null);
  const [robotCountsLoading, setRobotCountsLoading] = useState(false);

  const [reloadKey, setReloadKey] = useState(0);

  // 직접 입력 팝오버 — 바깥을 클릭하거나 Esc를 누르면 닫힌다(TeamSwitcher와 동일 패턴).
  useEffect(() => {
    if (!rangePickerOpen) return;

    const handlePointerDown = (event: MouseEvent) => {
      if (!rangePickerRef.current?.contains(event.target as Node)) {
        setRangePickerOpen(false);
      }
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setRangePickerOpen(false);
    };

    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, [rangePickerOpen]);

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
        setTeamId((current) =>
          current !== null && items.some((team) => team.id === current) ? current : items[0].id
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

  // 종 마스터 전체 — 팀과 무관해 한 번만 받는다(0.8).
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
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  // 이 팀이 실제로 관측한 종만 — 종 필터 드롭다운 옵션.
  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    getSpecies({ teamId, observedOnly: true })
      .then((items) => {
        if (!cancelled) setObservedSpecies(items);
      })
      .catch(() => {
        if (!cancelled) setObservedSpecies([]);
      });
    return () => {
      cancelled = true;
    };
  }, [teamId]);

  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    getRobots(teamId)
      .then((items) => {
        if (!cancelled) setRobots(items);
      })
      .catch(() => {
        if (!cancelled) setRobots([]);
      });
    return () => {
      cancelled = true;
    };
  }, [teamId, reloadKey]);

  // 핵심 통계 — KPI·시간대별·종별 분포는 전용 집계 API(5.5~5.7)가 있고, 검수 현황·
  // 신뢰도 구간은 전용 API가 없어 /detections를 필터만 바꿔 size=1로 여러 번 불러
  // totalElements만 읽는다(파생 지표). 전부 같은 기간·종 필터를 공유해서 한 effect로 묶는다.
  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    setDataLoading(true);
    setDataError(null);

    const species = speciesFilter || undefined;

    Promise.allSettled([
      getStatsSummary(teamId, { from, to, tz: TZ, species }),
      getStatsHourly(teamId, { from, to, tz: TZ, compare: true, species }),
      getStatsSpecies(teamId, { from, to }),
      Promise.all(
        VERIFICATION_META.map((meta) =>
          getDetectionCount({
            teamId,
            from,
            to,
            species,
            verificationStatus: meta.status,
            includeFalsePositive: meta.status === 'FALSE_POSITIVE',
          })
        )
      ),
      Promise.all([
        getDetectionCount({ teamId, from, to, species, minConfidence: 0.9 }),
        getDetectionCount({ teamId, from, to, species, minConfidence: 0.8, maxConfidence: 0.9 }),
        getDetectionCount({ teamId, from, to, species, maxConfidence: 0.8 }),
      ]),
      getDetectionCount({ teamId, from, to, species }),
    ]).then(([summaryR, hourlyR, speciesR, verificationR, confidenceR, trackCountR]) => {
      if (cancelled) return;

      setSummary(summaryR.status === 'fulfilled' ? summaryR.value : null);
      setHourly(hourlyR.status === 'fulfilled' ? hourlyR.value : null);
      setSpeciesDist(speciesR.status === 'fulfilled' ? speciesR.value : null);
      setTotalTrackCount(trackCountR.status === 'fulfilled' ? trackCountR.value : null);

      if (verificationR.status === 'fulfilled') {
        const [unverified, verified, corrected, falsePositive] = verificationR.value;
        setVerificationCounts({
          UNVERIFIED: unverified,
          VERIFIED: verified,
          CORRECTED: corrected,
          FALSE_POSITIVE: falsePositive,
        });
      } else {
        setVerificationCounts(null);
      }

      if (confidenceR.status === 'fulfilled') {
        const [high, mid, low] = confidenceR.value;
        setConfidenceCounts({ high, mid, low });
      } else {
        setConfidenceCounts(null);
      }

      if ([summaryR, hourlyR, speciesR].every((r) => r.status === 'rejected')) {
        setDataError('통계 데이터를 불러오지 못했습니다.');
      }

      setDataLoading(false);
    });

    return () => {
      cancelled = true;
    };
  }, [teamId, from, to, speciesFilter, reloadKey]);

  // 로봇별 감지량 — 로봇 목록이 별도로 도착하고, 로봇 수만큼 호출이 늘어나서 effect를 분리했다.
  useEffect(() => {
    if (teamId === null || robots.length === 0) {
      setRobotCounts([]);
      return;
    }
    let cancelled = false;
    setRobotCountsLoading(true);

    const species = speciesFilter || undefined;

    Promise.all(
      robots.map((robot) =>
        getDetectionCount({ teamId, from, to, species, robotUid: robot.robotUid }).then((count) => ({
          label: robot.name,
          value: count,
        }))
      )
    )
      .then((counts) => {
        if (cancelled) return;
        setRobotCounts([...counts].sort((a, b) => b.value - a.value));
      })
      .catch(() => {
        if (!cancelled) setRobotCounts([]);
      })
      .finally(() => {
        if (!cancelled) setRobotCountsLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, robots, from, to, speciesFilter, reloadKey]);

  const refreshAll = () => setReloadKey((key) => key + 1);

  // 종별 분포 도넛·범례 클릭 — 같은 종을 다시 클릭하면 필터를 해제한다(토글).
  // speciesFilter 하나만 바꾸면 KPI·시간대별·검수·로봇별·신뢰도 패널이 전부 그 종
  // 기준으로 다시 불려온다(이미 각자 speciesFilter를 의존성으로 갖고 있어서 이 한 줄로 충분하다).
  const handleSpeciesFilterToggle = (species: string) => {
    setSpeciesFilter((current) => (current === species ? '' : species));
  };

  const handlePresetClick = (id: PeriodPreset) => {
    setPreset(id);
    setCustomRange(null);
    setRangePickerOpen(false);
  };

  const handleApplyCustomRange = () => {
    if (!draftFrom || !draftTo || draftFrom > draftTo) return;
    setCustomRange({ from: draftFrom, to: draftTo });
    setPreset('custom');
    setRangePickerOpen(false);
  };

  // 지금 필터 바 그대로(팀·기간·종) CSV로 내려받는다 — 서버가 만들어 준 파일을 그대로 저장한다.
  const handleExport = () => {
    if (teamId === null) return;
    setExporting(true);
    setExportError(null);

    exportDetections({ teamId, from, to, species: speciesFilter || undefined, tz: TZ })
      .then(({ blob, filename }) => {
        const url = URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = url;
        link.download = filename ?? 'detections.csv';
        document.body.appendChild(link);
        link.click();
        link.remove();
        URL.revokeObjectURL(url);
      })
      .catch((err: unknown) => {
        setExportError(err instanceof Error ? err.message : 'CSV 내보내기에 실패했습니다.');
      })
      .finally(() => setExporting(false));
  };

  if (gateLoading) {
    return <div className="Stats-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="Stats-status">
        <p className="Stats-status-error">{gateError}</p>
        <div className="Stats-status-actions">
          <button type="button" className="Stats-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="Stats-status-button Stats-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  const selectedTeam = teams.find((team) => team.id === teamId) ?? null;
  const topSpeciesInfo = summary?.topSpecies ? speciesMap[summary.topSpecies.species] : undefined;

  // 종 필터가 걸리면 "검수율"은 그 종 기준으로 바꿔 보여준다. /stats/summary 자체엔
  // species 파라미터가 없어서(팀 전체 값만 준다), 이미 같은 species 필터로 받아 둔
  // verificationCounts에서 끌어다 쓴다 — 새 API 호출이 필요 없다.
  //   - 검수율: verificationCounts(= /detections를 상태별로 나눠 부른 값, 종 필터 포함)의
  //     (VERIFIED+CORRECTED)/(전체-FALSE_POSITIVE). summary.verifiedRatio와 분모 정의가
  //     같다(트랙=행 수 기준, 오탐 제외) — DetectionStatsMapper.xml의 statsWhere·trackCount 참고.
  // 평균 신뢰도는 종별 집계 API가 없어 팀 전체 값을 그대로 둔다(사용자 확인 완료) — 목록
  // API는 페이지당 최대 200건이라 근사해도 "최근 200건 평균"이 되어 부정확해진다.
  //
  // "총 감지 건수"는 totalTrackCount를 그대로 쓴다 — getDetectionCount가 이미 종 필터를
  // 반영해서 오므로 여기서 따로 분기할 필요가 없다(위 데이터 로딩 effect 참고).

  const speciesFilteredVerified = (() => {
    if (!speciesFilter || !verificationCounts) return null;
    const verified = verificationCounts.VERIFIED + verificationCounts.CORRECTED;
    const total = verificationCounts.UNVERIFIED + verified;
    return { count: verified, ratio: total > 0 ? verified / total : 0 };
  })();
  const displayedVerifiedRatio = speciesFilter ? (speciesFilteredVerified?.ratio ?? 0) : summary?.verifiedRatio;
  const displayedVerifiedCount = speciesFilter ? (speciesFilteredVerified?.count ?? 0) : summary?.verifiedCount;

  return (
    <div className="Stats">
      <SideNavBar activeItem="stats" />
      <div className="Stats-body">
        <TopBar variant="full" />
        <main className="Stats-content">
          <div className="Stats-heading-row">
            <h1 className="Stats-heading">통계 분석</h1>

            <div className="Stats-heading-team">
              {teams.length > 1 ? (
                <TeamSwitcher
                  teams={teams}
                  selectedTeamId={teamId}
                  onSelect={setTeamId}
                  className="Stats-team-switcher"
                />
              ) : (
                selectedTeam && <span className="Stats-team-name">{selectedTeam.name}</span>
              )}
            </div>
          </div>

          <section className="Stats-filter-bar">
            <div className="Stats-filter-controls">
              <div className="Stats-period-presets">
                {PERIOD_PRESETS.map((item) => (
                  <button
                    key={item.id}
                    type="button"
                    className={`Stats-period-button${
                      preset === item.id ? ' Stats-period-button--active' : ''
                    }`}
                    onClick={() => handlePresetClick(item.id)}
                  >
                    {item.label}
                  </button>
                ))}

                <div className="Stats-custom-range" ref={rangePickerRef}>
                  <button
                    type="button"
                    className={`Stats-period-button${
                      preset === 'custom' ? ' Stats-period-button--active' : ''
                    }`}
                    onClick={() => setRangePickerOpen((open) => !open)}
                  >
                    직접 입력
                  </button>

                  {rangePickerOpen && (
                    <div className="Stats-custom-range-popover">
                      <label className="Stats-custom-range-field">
                        시작일
                        <input
                          type="date"
                          value={draftFrom}
                          max={draftTo || undefined}
                          onChange={(event) => setDraftFrom(event.target.value)}
                        />
                      </label>
                      <label className="Stats-custom-range-field">
                        종료일
                        <input
                          type="date"
                          value={draftTo}
                          min={draftFrom || undefined}
                          onChange={(event) => setDraftTo(event.target.value)}
                        />
                      </label>
                      <button
                        type="button"
                        className="Stats-custom-range-apply"
                        disabled={!draftFrom || !draftTo || draftFrom > draftTo}
                        onClick={handleApplyCustomRange}
                      >
                        적용
                      </button>
                    </div>
                  )}
                </div>
              </div>

              <span className="Stats-date-range">{resolveRangeLabel(preset, customRange)}</span>

              <select
                className="Stats-species-select"
                value={speciesFilter}
                onChange={(event) => setSpeciesFilter(event.target.value)}
                aria-label="종 필터"
              >
                <option value="">전체 종</option>
                {observedSpecies.map((species) => (
                  <option key={species.species} value={species.species}>
                    {species.nameKo}
                    {species.count !== null ? ` (${formatCount(species.count)})` : ''}
                  </option>
                ))}
              </select>
            </div>

            <span className="Stats-tz-badge">KST 기준</span>

            <span className="Stats-moon-badge">
              오늘 밤 {moonPhase.label} · 조도 {formatConfidence(moonPhase.illumination)}
            </span>

            <button
              type="button"
              className="Stats-export-button"
              disabled={exporting || teamId === null}
              onClick={handleExport}
            >
              {exporting ? '내보내는 중...' : 'CSV 내보내기'}
            </button>
          </section>

          {dataError && <p className="Stats-error">{dataError}</p>}
          {exportError && <p className="Stats-error">{exportError}</p>}

          <section className="Stats-kpis">
            <div className="Stats-kpi Stats-kpi--total">
              <span className="Stats-kpi-label">총 감지 건수</span>
              <div className="Stats-kpi-body">
                <div className="Stats-kpi-value-row">
                  <strong className="Stats-kpi-value">
                    {dataLoading ? EMPTY_TEXT : formatCount(totalTrackCount)}
                  </strong>
                  {/* ★ 증감률(summary.detectionCountDelta)은 여전히 관측(encounter) 수 기준이다
                      — 이 값(트랙 수)과 정확히 같은 비율은 아니지만, 방향(↑/↓)과 대략적인
                      증감폭은 같이 움직이므로 그대로 둔다. 종을 필터링한 숫자 옆에 팀 전체
                      증감률을 붙이면 다른 종의 증감이 섞인 것처럼 보이니 필터가 없을 때만 보여준다. */}
                  {!speciesFilter && summary?.detectionCountDelta != null && (
                    <span
                      className={`Stats-kpi-delta${
                        summary.detectionCountDelta < 0 ? ' Stats-kpi-delta--down' : ''
                      }`}
                    >
                      {summary.detectionCountDelta >= 0 ? '↑' : '↓'}
                      {formatPercent1(Math.abs(summary.detectionCountDelta))}
                    </span>
                  )}
                </div>
                <Sparkline
                  // trend가 바뀔 때마다 리마운트시켜 "그려지는" CSS 애니메이션이 다시
                  // 재생되게 한다 — 같은 DOM 노드를 계속 쓰면 애니메이션은 최초 1회만 돈다.
                  key={(summary?.trend ?? []).map((point) => `${point.date}:${point.count}`).join(',')}
                  values={(summary?.trend ?? []).map((point) => point.count)}
                  dates={(summary?.trend ?? []).map((point) => point.date)}
                />
              </div>
            </div>

            <div className="Stats-kpi Stats-kpi--confidence">
              <span className="Stats-kpi-label">평균 신뢰도</span>
              <div className="Stats-kpi-gauge-wrap">
                <RadialGauge
                  value={summary?.avgConfidence ?? 0}
                  label={dataLoading ? EMPTY_TEXT : formatConfidence(summary?.avgConfidence)}
                />
              </div>
            </div>

            <div className="Stats-kpi Stats-kpi--top-species">
              <span className="Stats-kpi-label">최다 관측 종</span>
              {summary?.topSpecies ? (
                <div className="Stats-kpi-species">
                  <div className="Stats-kpi-species-row">
                    <span className="Stats-kpi-species-name">
                      {formatSpeciesName(summary.topSpecies.species, speciesMap)}
                    </span>
                    <span className="Stats-kpi-species-ratio">
                      {formatPercent1(summary.topSpecies.ratio)}
                    </span>
                  </div>
                  {topSpeciesInfo?.scientificName && (
                    <span className="Stats-kpi-species-scientific">
                      {topSpeciesInfo.scientificName}
                    </span>
                  )}
                  {speciesDist && speciesDist.items.length > 1 && (
                    <div className="Stats-kpi-species-bars">
                      <HorizontalBarList
                        items={speciesDist.items.slice(0, 4).map((item, index) => ({
                          label: formatSpeciesName(item.species, speciesMap),
                          value: item.count,
                          color: getSpeciesColor(speciesMap[item.species]?.colorHex, index),
                        }))}
                      />
                    </div>
                  )}
                </div>
              ) : (
                <span className="Stats-kpi-empty">{dataLoading ? EMPTY_TEXT : '관측 없음'}</span>
              )}
              <span
                className="Stats-kpi-accent"
                style={{ background: topSpeciesInfo?.colorHex ?? 'var(--bento-text-tertiary)' }}
              />
            </div>

            <div className="Stats-kpi Stats-kpi--verified">
              <span className="Stats-kpi-label">검수율</span>
              {verificationCounts ? (
                <div className="Stats-kpi-verified-chart">
                  <DonutChart
                    segments={VERIFICATION_META.map((meta) => ({
                      label: meta.label,
                      value: verificationCounts[meta.status],
                      color: meta.color,
                    }))}
                    centerLabel={dataLoading ? EMPTY_TEXT : formatConfidence(displayedVerifiedRatio)}
                    size={80}
                  />
                  <span className="Stats-kpi-sub">
                    {summary ? `${formatCount(displayedVerifiedCount)}건 검수` : EMPTY_TEXT}
                  </span>
                  <ul className="Stats-kpi-verified-legend">
                    {VERIFICATION_META.map((meta) => (
                      <li key={meta.status}>
                        <span
                          className="Stats-kpi-verified-legend-dot"
                          style={{ background: meta.color }}
                        />
                        {meta.label}
                      </li>
                    ))}
                  </ul>
                </div>
              ) : (
                <span className="Stats-kpi-empty">{dataLoading ? EMPTY_TEXT : '데이터 없음'}</span>
              )}
            </div>
          </section>

          <section className="Stats-panel">
            <h2 className="Stats-panel-title">시간대별 탐지 활동</h2>
            {hourly ? (
              <>
                <HourlyChart items={hourly.items} />
                <div className="Stats-legend">
                  <span className="Stats-legend-item">
                    <span className="Stats-legend-dot Stats-legend-dot--main" />
                    선택 기간
                  </span>
                  <span className="Stats-legend-item">
                    <span className="Stats-legend-dot Stats-legend-dot--compare" />
                    직전 기간
                  </span>
                </div>
              </>
            ) : (
              <p className="Stats-panel-empty">
                {dataLoading ? '불러오는 중...' : '시간대별 데이터가 없습니다.'}
              </p>
            )}
          </section>

          <section className="Stats-panel-row">
            <div className="Stats-panel Stats-panel--half">
              <div className="Stats-panel-title-row">
                <h2 className="Stats-panel-title">종별 분포</h2>
                {speciesFilter && (
                  <button
                    type="button"
                    className="Stats-species-filter-clear"
                    onClick={() => setSpeciesFilter('')}
                  >
                    {formatSpeciesName(speciesFilter, speciesMap)} 필터 해제 ×
                  </button>
                )}
              </div>
              {speciesDist && speciesDist.items.length > 0 ? (
                <div className="Stats-species-dist">
                  <DonutChart
                    segments={speciesDist.items.map((item, index) => ({
                      id: item.species,
                      label: formatSpeciesName(item.species, speciesMap),
                      value: item.count,
                      color: getSpeciesColor(speciesMap[item.species]?.colorHex, index),
                    }))}
                    centerLabel={`관측 ${speciesDist.speciesCount}종`}
                    selectedId={speciesFilter || undefined}
                    onSegmentClick={(seg) => seg.id && handleSpeciesFilterToggle(seg.id)}
                  />
                  <ul className="Stats-species-legend">
                    {speciesDist.items.map((item, index) => (
                      <li key={item.species} className="Stats-species-legend-item">
                        <button
                          type="button"
                          className={`Stats-species-legend-button${
                            item.species === speciesFilter ? ' Stats-species-legend-button--active' : ''
                          }`}
                          onClick={() => handleSpeciesFilterToggle(item.species)}
                        >
                          <span
                            className="Stats-species-legend-dot"
                            style={{ background: getSpeciesColor(speciesMap[item.species]?.colorHex, index) }}
                          />
                          <span className="Stats-species-legend-name">
                            {formatSpeciesName(item.species, speciesMap)}
                          </span>
                          <span className="Stats-species-legend-count">
                            {formatCount(item.count)}건 ·{' '}
                            {formatPercent1(item.count / (speciesDist.total || 1))}
                          </span>
                        </button>
                      </li>
                    ))}
                  </ul>
                </div>
              ) : (
                <p className="Stats-panel-empty">
                  {dataLoading ? '불러오는 중...' : '종별 분포 데이터가 없습니다.'}
                </p>
              )}
            </div>

            <div className="Stats-panel Stats-panel--half">
              <h2 className="Stats-panel-title">검수 진행 현황</h2>
              {verificationCounts ? (
                <StackedBar
                  segments={VERIFICATION_META.map((meta) => ({
                    label: meta.label,
                    value: verificationCounts[meta.status],
                    color: meta.color,
                  }))}
                  formatValue={(value) => `${formatCount(value)}건`}
                />
              ) : (
                <p className="Stats-panel-empty">
                  {dataLoading ? '불러오는 중...' : '검수 현황 데이터가 없습니다.'}
                </p>
              )}
            </div>
          </section>

          <section className="Stats-panel-row">
            <div className="Stats-panel Stats-panel--half">
              <h2 className="Stats-panel-title">로봇별 감지량</h2>
              {robotCountsLoading ? (
                <p className="Stats-panel-empty">불러오는 중...</p>
              ) : robotCounts.length > 0 ? (
                <HorizontalBarList items={robotCounts} />
              ) : (
                <p className="Stats-panel-empty">등록된 로봇이 없습니다.</p>
              )}
            </div>

            <div className="Stats-panel Stats-panel--half">
              <h2 className="Stats-panel-title">신뢰도 구간</h2>
              {confidenceCounts ? (
                <StackedBar
                  segments={[
                    { label: '90% 이상', value: confidenceCounts.high, color: 'var(--bento-accent)' },
                    { label: '80~90%', value: confidenceCounts.mid, color: '#9a6b00' },
                    { label: '80% 미만', value: confidenceCounts.low, color: '#a7344c' },
                  ]}
                  formatValue={(value) => `${formatCount(value)}건`}
                />
              ) : (
                <p className="Stats-panel-empty">
                  {dataLoading ? '불러오는 중...' : '신뢰도 데이터가 없습니다.'}
                </p>
              )}
            </div>
          </section>
        </main>
      </div>
    </div>
  );
}

export default Stats;
