import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import TeamSwitcher from '../components/TeamSwitcher';
import MarkdownBody from '../components/MarkdownBody';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getDailyReport, DailyReportResponse, ReportHighlight, ReportHighlightType } from '../api/reports';
import { todayKstDateOnly } from '../utils/period';
import './DailyReport.css';

// FRONTEND_HANDOFF_20260805.md 5장 — 리포트는 팀 구분이 없다(전역 1건, 로봇이
// 1대뿐이라). teamId는 안 보낸다. 없는 날짜는 404 REPORT_NOT_FOUND가 "정상"이고
// (주말·미가동), 그 외 실패만 진짜 에러다 — api/reports.ts가 이미 그 둘을
// null vs throw로 구분해서 준다.

const HIGHLIGHT_META: Record<ReportHighlightType, { icon: string; label: string }> = {
  SPECIES_SPIKE: { icon: '📈', label: '종 급증' },
  ROBOT_FAULT: { icon: '⚠️', label: '로봇 장애' },
  NEW_REGION: { icon: '📍', label: '신규 구역' },
  REID_READY: { icon: '🧬', label: '개체식별 준비' },
};

// date는 시간대 없는 순수 캘린더 날짜(YYYY-MM-DD)다. "+09:00" 오프셋을 붙여 Date로
// 파싱하면 KST 자정이 UTC로는 전날 15:00이 되어 getUTCDate()가 하루 밀린 값을 돌려주고,
// 그 상태로 날짜를 옮기면 결과가 항상 하루 적게 나온다(이전 버튼은 2일, 다음 버튼은 그대로).
// UTC 컴포넌트로 직접 구성해 이 오프셋 함정을 피한다.
function shiftKstDate(date: string, deltaDays: number): string {
  const [year, month, day] = date.split('-').map(Number);
  const d = new Date(Date.UTC(year, month - 1, day));
  d.setUTCDate(d.getUTCDate() + deltaDays);
  return d.toISOString().slice(0, 10);
}

function DailyReport() {
  const navigate = useNavigate();

  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);

  const [date, setDate] = useState(todayKstDateOnly);
  const [report, setReport] = useState<DailyReportResponse | null>(null);
  const [notFound, setNotFound] = useState(false);
  const [dataLoading, setDataLoading] = useState(true);
  const [dataError, setDataError] = useState<string | null>(null);

  // 팀 게이트 — Individuals.tsx와 동일 패턴.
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

  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    setDataLoading(true);
    setDataError(null);
    setNotFound(false);
    setReport(null);

    getDailyReport(date)
      .then((res) => {
        if (cancelled) return;
        if (res === null) {
          setNotFound(true);
        } else {
          setReport(res);
        }
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setDataError(err instanceof Error ? err.message : '일일 리포트를 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setDataLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, date, reloadKey]);

  const refreshAll = () => setReloadKey((key) => key + 1);

  if (gateLoading) {
    return <div className="DailyReport-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="DailyReport-status">
        <p className="DailyReport-status-error">{gateError}</p>
        <div className="DailyReport-status-actions">
          <button type="button" className="DailyReport-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="DailyReport-status-button DailyReport-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  const selectedTeam = teams.find((team) => team.id === teamId) ?? null;
  const isToday = date === todayKstDateOnly();

  return (
    <div className="DailyReport">
      <SideNavBar activeItem="reports" />
      <div className="DailyReport-body">
        <TopBar variant="full" />
        <main className="DailyReport-content">
          <header className="DailyReport-header">
            <div className="DailyReport-header-title">
              <h1>일일 리포트</h1>
              {teams.length > 1 ? (
                <TeamSwitcher
                  teams={teams}
                  selectedTeamId={teamId}
                  onSelect={setTeamId}
                  className="DailyReport-team-switcher"
                />
              ) : (
                selectedTeam && <span className="DailyReport-team-name">{selectedTeam.name}</span>
              )}
            </div>

            <div className="DailyReport-date-nav">
              <button type="button" onClick={() => setDate((d) => shiftKstDate(d, -1))} aria-label="전날">
                ‹
              </button>
              <input
                type="date"
                value={date}
                max={todayKstDateOnly()}
                onChange={(event) => event.target.value && setDate(event.target.value)}
                aria-label="리포트 날짜"
              />
              <button
                type="button"
                onClick={() => setDate((d) => shiftKstDate(d, 1))}
                disabled={isToday}
                aria-label="다음날"
              >
                ›
              </button>
            </div>
          </header>

          {dataLoading ? (
            <p className="DailyReport-status-inline">불러오는 중...</p>
          ) : dataError ? (
            <div className="DailyReport-empty">
              <h2>리포트를 불러오지 못했습니다</h2>
              <p>{dataError}</p>
              <button type="button" className="DailyReport-retry" onClick={refreshAll}>
                다시 시도
              </button>
            </div>
          ) : notFound ? (
            // 404 REPORT_NOT_FOUND — 그날 리포트가 원래 없는 정상 상태(주말·미가동 등)다.
            <div className="DailyReport-empty">
              <h2>이 날짜엔 리포트가 없습니다</h2>
              <p>
                Core AI가 매일 08:30(KST)에 전일자 리포트를 자동 생성합니다.
                로봇이 가동되지 않았거나 아직 생성되지 않은 날짜일 수 있습니다.
              </p>
            </div>
          ) : report ? (
            <>
              {report.highlights.length > 0 && (
                <section className="DailyReport-highlights">
                  {report.highlights.map((highlight, idx) => (
                    <HighlightCard key={idx} highlight={highlight} />
                  ))}
                </section>
              )}
              <article className="DailyReport-article">
                <MarkdownBody markdown={report.body} />
              </article>
            </>
          ) : null}
        </main>
      </div>
    </div>
  );
}

function HighlightCard({ highlight }: { highlight: ReportHighlight }) {
  // 모르는 type도 카드로는 뜨게 — 계약 원문 3장 "type 어휘는 확장 가능".
  const meta = HIGHLIGHT_META[highlight.type] ?? { icon: '✨', label: highlight.type };

  return (
    <div className="DailyReport-highlight-card">
      <span className="DailyReport-highlight-icon" aria-hidden="true">
        {meta.icon}
      </span>
      <div className="DailyReport-highlight-body">
        <span className="DailyReport-highlight-label">{meta.label}</span>
        <p>{highlight.text}</p>
      </div>
    </div>
  );
}

export default DailyReport;
