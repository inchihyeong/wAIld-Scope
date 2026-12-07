import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import TeamSwitcher from '../components/TeamSwitcher';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getSpecies, SpeciesResponse } from '../api/species';
import {
  getIndividuals,
  updateIndividualNickname,
  setIndividualStatus,
  mergeIndividual,
  IndividualResponse,
  IndividualStatus,
} from '../api/individuals';
import { formatCount, formatKstTime, formatRelativeKorean, formatSpeciesName, EMPTY_TEXT } from '../utils/format';
import { getPageNumbers } from '../utils/pagination';
import './Individuals.css';

const PAGE_SIZE = 24;
const STATUS_FILTERS: { id: IndividualStatus | ''; label: string }[] = [
  { id: '', label: '전체 상태' },
  { id: 'CONFIRMED', label: '확정' },
  { id: 'UNCONFIRMED', label: '미확정' },
];

// 개체 관리 종 필터는 이 4종만 노출한다 — 삵/반달가슴곰/담비/오소리.
const SPECIES_FILTER_ORDER = ['leopard_cat', 'asiatic_black_bear', 'yellow_throated_marten', 'badger'];

function Individuals() {
  const navigate = useNavigate();

  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);

  const [speciesMap, setSpeciesMap] = useState<Record<string, SpeciesResponse>>({});

  const [speciesFilter, setSpeciesFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState<IndividualStatus | ''>('');
  const [searchInput, setSearchInput] = useState('');
  const [searchQuery, setSearchQuery] = useState('');
  const [page, setPage] = useState(0);

  const [items, setItems] = useState<IndividualResponse[]>([]);
  const [totalElements, setTotalElements] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [dataLoading, setDataLoading] = useState(true);
  const [dataError, setDataError] = useState<string | null>(null);

  const [mergeMode, setMergeMode] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<number>>(new Set());
  const [mergeTarget, setMergeTarget] = useState<number | null>(null);
  const [merging, setMerging] = useState(false);
  const [mergeError, setMergeError] = useState<string | null>(null);

  const [detailItem, setDetailItem] = useState<IndividualResponse | null>(null);
  const [nicknameDraft, setNicknameDraft] = useState('');
  const [savingNickname, setSavingNickname] = useState(false);
  const [nicknameError, setNicknameError] = useState<string | null>(null);
  const [confirmingIndividual, setConfirmingIndividual] = useState(false);
  const [confirmError, setConfirmError] = useState<string | null>(null);

  // 팀 게이트 — 다른 화면과 동일 패턴.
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

  // 종 마스터 전체 — 이름·학명·색상 조회용.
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

  // 검색어 입력은 300ms 디바운스 — 타이핑마다 요청을 보내지 않는다.
  useEffect(() => {
    const timer = setTimeout(() => {
      setSearchQuery(searchInput.trim());
      setPage(0);
    }, 300);
    return () => clearTimeout(timer);
  }, [searchInput]);

  useEffect(() => {
    if (teamId === null) return;
    let cancelled = false;
    setDataLoading(true);
    setDataError(null);

    getIndividuals({
      teamId,
      species: speciesFilter || undefined,
      status: statusFilter || undefined,
      q: searchQuery || undefined,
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
          setDataError(err instanceof Error ? err.message : '개체 목록을 불러오지 못했습니다.');
        }
      })
      .finally(() => {
        if (!cancelled) setDataLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, speciesFilter, statusFilter, searchQuery, page, reloadKey]);

  const refreshAll = () => setReloadKey((key) => key + 1);

  const changeSpeciesFilter = (value: string) => {
    setSpeciesFilter(value);
    setPage(0);
  };

  const changeStatusFilter = (value: IndividualStatus | '') => {
    setStatusFilter(value);
    setPage(0);
  };

  const toggleMergeMode = () => {
    setMergeMode((on) => !on);
    setSelectedIds(new Set());
    setMergeTarget(null);
    setMergeError(null);
  };

  const toggleSelect = (id: number) => {
    setSelectedIds((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      if (mergeTarget !== null && !next.has(mergeTarget)) setMergeTarget(null);
      return next;
    });
  };

  const selectedList = useMemo(
    () => items.filter((item) => selectedIds.has(item.id)),
    [items, selectedIds]
  );

  const handleMergeConfirm = () => {
    if (mergeTarget === null || selectedIds.size < 2) return;
    setMerging(true);
    setMergeError(null);

    const sources = Array.from(selectedIds).filter((id) => id !== mergeTarget);

    (async () => {
      try {
        for (const sourceId of sources) {
          // eslint-disable-next-line no-await-in-loop
          await mergeIndividual(sourceId, mergeTarget);
        }
        setMergeMode(false);
        setSelectedIds(new Set());
        setMergeTarget(null);
        refreshAll();
      } catch (err) {
        setMergeError(err instanceof Error ? err.message : '병합에 실패했습니다.');
      } finally {
        setMerging(false);
      }
    })();
  };

  const openDetail = (item: IndividualResponse) => {
    setDetailItem(item);
    setNicknameDraft(item.nickname ?? '');
    setNicknameError(null);
    setConfirmError(null);
  };

  const closeDetail = () => {
    setDetailItem(null);
    setNicknameError(null);
    setConfirmError(null);
  };

  const saveNickname = () => {
    if (!detailItem) return;
    setSavingNickname(true);
    setNicknameError(null);

    updateIndividualNickname(detailItem.id, nicknameDraft.trim())
      .then(() => {
        closeDetail();
        refreshAll();
      })
      .catch((err: unknown) => {
        setNicknameError(err instanceof Error ? err.message : '닉네임 수정에 실패했습니다.');
      })
      .finally(() => setSavingNickname(false));
  };

  const handleConfirmIndividual = () => {
    if (!detailItem) return;
    setConfirmingIndividual(true);
    setConfirmError(null);

    setIndividualStatus(detailItem.id, 'CONFIRMED')
      .then(() => {
        closeDetail();
        refreshAll();
      })
      .catch((err: unknown) => {
        setConfirmError(err instanceof Error ? err.message : '상태 변경에 실패했습니다.');
      })
      .finally(() => setConfirmingIndividual(false));
  };

  if (gateLoading) {
    return <div className="Individuals-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="Individuals-status">
        <p className="Individuals-status-error">{gateError}</p>
        <div className="Individuals-status-actions">
          <button type="button" className="Individuals-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="Individuals-status-button Individuals-status-button--secondary"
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
    <div className="Individuals">
      <SideNavBar activeItem="individuals" />
      <div className="Individuals-body">
        <TopBar variant="full" />
        <main className="Individuals-content">
          <header className="Individuals-header">
            <div className="Individuals-header-title">
              <h1>개체 관리</h1>
              {teams.length > 1 ? (
                <TeamSwitcher
                  teams={teams}
                  selectedTeamId={teamId}
                  onSelect={setTeamId}
                  className="Individuals-team-switcher"
                />
              ) : (
                selectedTeam && <span className="Individuals-team-name">{selectedTeam.name}</span>
              )}
            </div>
            <div className="Individuals-search">
              <input
                type="search"
                placeholder="ID 또는 종 검색..."
                value={searchInput}
                onChange={(event) => setSearchInput(event.target.value)}
                aria-label="개체 검색"
              />
            </div>
          </header>

          <section className="Individuals-action-bar">
            <div className="Individuals-filters">
              <span className="Individuals-filters-label">필터:</span>
              <button
                type="button"
                className={`Individuals-chip${speciesFilter === '' ? ' Individuals-chip--active' : ''}`}
                onClick={() => changeSpeciesFilter('')}
              >
                전체 종
              </button>
              {SPECIES_FILTER_ORDER.map((code) => (
                <button
                  key={code}
                  type="button"
                  className={`Individuals-chip${
                    speciesFilter === code ? ' Individuals-chip--active' : ''
                  }`}
                  onClick={() => changeSpeciesFilter(code)}
                >
                  {formatSpeciesName(code, speciesMap)}
                </button>
              ))}
              <span className="Individuals-filters-divider" />
              {STATUS_FILTERS.map((status) => (
                <button
                  key={status.id || 'all'}
                  type="button"
                  className={`Individuals-chip${
                    statusFilter === status.id ? ' Individuals-chip--active' : ''
                  }`}
                  onClick={() => changeStatusFilter(status.id)}
                >
                  {status.label}
                </button>
              ))}
            </div>

            <button
              type="button"
              className={`Individuals-merge-button${mergeMode ? ' Individuals-merge-button--active' : ''}`}
              onClick={toggleMergeMode}
            >
              {mergeMode ? '병합 취소' : '개체 병합'}
            </button>
          </section>

          {dataError && <p className="Individuals-error">{dataError}</p>}

          <section className="Individuals-grid">
            {dataLoading ? (
              <p className="Individuals-grid-status">불러오는 중...</p>
            ) : items.length === 0 && speciesFilter === '' && statusFilter === '' && searchQuery === '' ? (
              <div className="Individuals-empty">
                <h2>아직 등록된 개체가 없습니다</h2>
                <p>
                  개체 식별은 2차 기능입니다 — AI가 아직 감지별 개체 ID를 판별해 보내지 않아
                  목록이 비어 있습니다.
                </p>
              </div>
            ) : items.length === 0 ? (
              <p className="Individuals-grid-status">조건에 맞는 개체가 없습니다.</p>
            ) : (
              items.map((item) => (
                <IndividualCard
                  key={item.id}
                  item={item}
                  speciesMap={speciesMap}
                  mergeMode={mergeMode}
                  selected={selectedIds.has(item.id)}
                  onToggleSelect={() => toggleSelect(item.id)}
                  onOpenDetail={() => openDetail(item)}
                />
              ))
            )}
          </section>

          {totalPages > 1 && (
            <nav className="Individuals-pagination" aria-label="페이지">
              <button type="button" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
                ‹
              </button>
              {getPageNumbers(page + 1, totalPages).map((entry, index) =>
                entry === 'ellipsis' ? (
                  <span key={`ellipsis-${index}`} className="Individuals-pagination-ellipsis">
                    …
                  </span>
                ) : (
                  <button
                    key={entry}
                    type="button"
                    className={entry === page + 1 ? 'Individuals-pagination-page--active' : undefined}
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
            <p className="Individuals-total">총 {formatCount(totalElements)}개체</p>
          )}
        </main>
      </div>

      {mergeMode && selectedIds.size >= 2 && (
        <div className="Individuals-merge-bar">
          <span>{selectedIds.size}개 선택됨</span>
          <select
            value={mergeTarget ?? ''}
            onChange={(event) => setMergeTarget(Number(event.target.value))}
            aria-label="유지할 개체"
          >
            <option value="" disabled>
              유지할 개체 선택
            </option>
            {selectedList.map((item) => (
              <option key={item.id} value={item.id}>
                {item.nickname ?? item.label}
              </option>
            ))}
          </select>
          {mergeError && <span className="Individuals-merge-bar-error">{mergeError}</span>}
          <button
            type="button"
            disabled={mergeTarget === null || merging}
            onClick={handleMergeConfirm}
          >
            {merging ? '병합 중...' : '병합 실행'}
          </button>
        </div>
      )}

      {detailItem && (
        <div className="Individuals-modal-backdrop" onClick={closeDetail}>
          <div
            className="Individuals-modal"
            role="dialog"
            aria-modal="true"
            onClick={(event) => event.stopPropagation()}
          >
            <button type="button" className="Individuals-modal-close" onClick={closeDetail} aria-label="닫기">
              ×
            </button>
            <h2>{detailItem.nickname ?? detailItem.label}</h2>
            {detailItem.nickname && <p className="Individuals-modal-label">{detailItem.label}</p>}
            <p className="Individuals-modal-species">
              {formatSpeciesName(detailItem.species, speciesMap)}
              {speciesMap[detailItem.species]?.scientificName && (
                <em> {speciesMap[detailItem.species]?.scientificName}</em>
              )}
            </p>

            <dl className="Individuals-modal-fields">
              <div>
                <dt>상태</dt>
                <dd>
                  {detailItem.status === 'CONFIRMED' ? '확정' : '미확정'}
                  {detailItem.status === 'UNCONFIRMED' && (
                    <button
                      type="button"
                      className="Individuals-modal-confirm-button"
                      disabled={confirmingIndividual}
                      onClick={handleConfirmIndividual}
                    >
                      {confirmingIndividual ? '처리 중...' : '확정으로 표시'}
                    </button>
                  )}
                </dd>
              </div>
              <div>
                <dt>총 관측</dt>
                <dd>{formatCount(detailItem.seenCount)}건</dd>
              </div>
              <div>
                <dt>첫 관측</dt>
                <dd>{formatKstTime(detailItem.firstSeenAt)}</dd>
              </div>
              <div>
                <dt>마지막 관측</dt>
                <dd>{formatKstTime(detailItem.lastSeenAt)}</dd>
              </div>
            </dl>

            <label className="Individuals-modal-nickname-label" htmlFor="individual-nickname">
              닉네임
            </label>
            <input
              id="individual-nickname"
              type="text"
              value={nicknameDraft}
              onChange={(event) => setNicknameDraft(event.target.value)}
              maxLength={100}
              placeholder="닉네임 없음"
            />
            {nicknameError && <p className="Individuals-modal-error">{nicknameError}</p>}
            {confirmError && <p className="Individuals-modal-error">{confirmError}</p>}
            <button
              type="button"
              className="Individuals-modal-save"
              disabled={savingNickname}
              onClick={saveNickname}
            >
              {savingNickname ? '저장 중...' : '저장'}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

interface IndividualCardProps {
  item: IndividualResponse;
  speciesMap: Record<string, SpeciesResponse>;
  mergeMode: boolean;
  selected: boolean;
  onToggleSelect: () => void;
  onOpenDetail: () => void;
}

function IndividualCard({
  item,
  speciesMap,
  mergeMode,
  selected,
  onToggleSelect,
  onOpenDetail,
}: IndividualCardProps) {
  const title = item.nickname ?? item.label;
  const scientificName = speciesMap[item.species]?.scientificName;
  const isRecent = Date.now() - new Date(item.lastSeenAt).getTime() < 24 * 60 * 60 * 1000;

  return (
    <div
      className={`Individuals-card${mergeMode ? ' Individuals-card--selectable' : ''}${
        selected ? ' Individuals-card--selected' : ''
      }`}
      onClick={mergeMode ? onToggleSelect : undefined}
    >
      <span
        className={`Individuals-card-accent${
          item.status === 'CONFIRMED' ? ' Individuals-card-accent--confirmed' : ''
        }`}
      />
      {mergeMode ? (
        <input
          type="checkbox"
          className="Individuals-card-checkbox"
          checked={selected}
          onChange={onToggleSelect}
          onClick={(event) => event.stopPropagation()}
          aria-label={`${title} 선택`}
        />
      ) : (
        <span
          className={`Individuals-card-status${
            item.status === 'CONFIRMED' ? ' Individuals-card-status--confirmed' : ''
          }`}
        >
          {item.status === 'CONFIRMED' ? '확정' : '미확정'}
        </span>
      )}

      <div className="Individuals-card-body">
        <h3>{title}</h3>
        {item.nickname && <p className="Individuals-card-sublabel">{item.label}</p>}
        <p className="Individuals-card-species">
          {formatSpeciesName(item.species, speciesMap)}
          {scientificName && <em> {scientificName}</em>}
        </p>

        <dl className="Individuals-card-stats">
          <div>
            <dt>첫 관측</dt>
            <dd>{formatKstTime(item.firstSeenAt).split(' ')[0] ?? EMPTY_TEXT}</dd>
          </div>
          <div>
            <dt>총 관측</dt>
            <dd>{formatCount(item.seenCount)}건</dd>
          </div>
          <div>
            <dt>마지막 관측</dt>
            <dd className={isRecent ? 'Individuals-card-stats-recent' : undefined}>
              {formatRelativeKorean(item.lastSeenAt)}
            </dd>
          </div>
        </dl>

        {!mergeMode && (
          <button
            type="button"
            className="Individuals-card-detail-button"
            onClick={(event) => {
              event.stopPropagation();
              onOpenDetail();
            }}
          >
            상세 정보
          </button>
        )}
      </div>
    </div>
  );
}

export default Individuals;
