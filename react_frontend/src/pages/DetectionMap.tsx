import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Map, CustomOverlayMap, useKakaoLoader } from 'react-kakao-maps-sdk';
import SideNavBar from '../components/SideNavBar';
import TopBar from '../components/TopBar';
import TeamSwitcher from '../components/TeamSwitcher';
import DetectionModal from '../components/DetectionModal';
import ErrorBoundary from '../components/ErrorBoundary';
import { getMyTeams, TeamSummaryResponse } from '../api/team';
import { useSelectedTeam } from '../context/SelectedTeamContext';
import { getSpecies, SpeciesResponse } from '../api/species';
import {
  getDetectionMarkers,
  getDetectionHeatmap,
  MapMarkerItem,
  HeatmapCell,
  MapBounds,
} from '../api/map';
import { getDetectionDetail, DetectionDetailResponse, DetectionSummaryResponse } from '../api/detection';
import { PERIOD_PRESETS, PeriodPreset, getPeriodRange } from '../utils/period';
import { formatConfidence, formatKstTime, formatSpeciesName } from '../utils/format';
import { getSpeciesColor } from '../utils/speciesColor';
import './DetectionMap.css';

const KAKAO_KEY = process.env.REACT_APP_KAKAO_MAP_KEY ?? '';
// 실제 로봇 배치 지역 예시(설악산·지리산권)를 기본 중심으로 둔다 — 팀 데이터가 아직 없을 때도
// 빈 바다 한가운데가 뜨지 않게. level은 카카오 축척(숫자가 작을수록 확대) — 13이면 도 단위가 보인다.
const DEFAULT_CENTER = { lat: 36.5, lng: 127.8 };
const DEFAULT_LEVEL = 13;

// 진입 시 가장 많이 탐지된 지점으로 확대해서 보여줄 때 쓰는 값들.
// KOREA_BOUNDS는 뷰포트와 무관하게 "지금 화면에 뭐가 보이든" 전국 히트맵을 한 번 조회하기 위한 범위다.
const KOREA_BOUNDS: MapBounds = { minLat: 33, maxLat: 39, minLng: 124, maxLng: 132 };
const HOTSPOT_LEVEL = 6;

type MapMode = 'marker' | 'heatmap';

function boundsFromMap(map: kakao.maps.Map): MapBounds {
  const bounds = map.getBounds();
  const sw = bounds.getSouthWest();
  const ne = bounds.getNorthEast();
  return { minLat: sw.getLat(), maxLat: ne.getLat(), minLng: sw.getLng(), maxLng: ne.getLng() };
}

// 같은 지점(카메라 고정 위치)에서 여러 종이 탐지되면 마커가 정확히 겹친다 — 소수 5자리(~1m)
// 격자로 묶어 하나의 마커로 합치고, 팝업에서 옆으로 넘겨보게 한다.
function groupKeyOf(item: { lat: number; lng: number }): string {
  return `${item.lat.toFixed(5)},${item.lng.toFixed(5)}`;
}

// 지도 팝업은 상세(5.3)를 직접 받아 쓰고, "상세 보기"를 누르면 이미 앱 전역에서 쓰는
// DetectionModal을 재사용한다 — 그 컴포넌트는 목록 응답 모양(DetectionSummaryResponse)을
// 기대하므로 상세 응답에서 같은 모양으로 옮겨 담는다(individual 객체 → individualId/Label 등).
function toSummaryLike(detail: DetectionDetailResponse): DetectionSummaryResponse {
  return {
    id: detail.id,
    robotUid: detail.robotUid,
    robotName: detail.robotName,
    species: detail.species,
    originalSpecies: detail.originalSpecies,
    confidence: detail.confidence,
    verificationStatus: detail.verificationStatus,
    lat: detail.lat,
    lng: detail.lng,
    temperature: detail.temperature,
    humidity: detail.humidity,
    imageUrl: detail.imageUrl,
    individualId: detail.individual?.id ?? null,
    individualLabel: detail.individual?.label ?? null,
    detectedAt: detail.detectedAt,
  };
}

function DetectionMap() {
  const navigate = useNavigate();

  const [teams, setTeams] = useState<TeamSummaryResponse[]>([]);
  const { teamId, setTeamId } = useSelectedTeam();
  const [gateLoading, setGateLoading] = useState(true);
  const [gateError, setGateError] = useState<string | null>(null);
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

  const refreshAll = () => setReloadKey((key) => key + 1);

  if (gateLoading) {
    return <div className="DetectionMap-status">불러오는 중...</div>;
  }

  if (gateError) {
    return (
      <div className="DetectionMap-status">
        <p className="DetectionMap-status-error">{gateError}</p>
        <div className="DetectionMap-status-actions">
          <button type="button" className="DetectionMap-status-button" onClick={refreshAll}>
            다시 시도
          </button>
          <button
            type="button"
            className="DetectionMap-status-button DetectionMap-status-button--secondary"
            onClick={() => navigate('/')}
          >
            로그인 화면으로
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="DetectionMap">
      <SideNavBar activeItem="map" />
      <div className="DetectionMap-body">
        <TopBar variant="full" />
        <main className="DetectionMap-canvas-wrap">
          {!KAKAO_KEY ? (
            <div className="DetectionMap-config-notice">
              <p>카카오맵 API 키가 설정되지 않았습니다.</p>
              <p className="DetectionMap-config-notice-sub">
                react_frontend/.env의 REACT_APP_KAKAO_MAP_KEY에 발급받은 JavaScript 키를 넣어주세요.
              </p>
            </div>
          ) : (
            teamId !== null && (
              // 카카오맵은 외부 SDK가 DOM을 직접 조작해서 기기·브라우저별로 예외를 던질
              // 여지가 특히 크다 — 여기서만 못 잡으면 페이지 전체가(사이드바·탑바까지)
              // 흰 화면으로 꺼진다. key로 팀이 바뀔 때마다 캔버스를 새로 마운트해
              // 이전 에러 상태가 새 팀에 남아있지 않게 한다.
              <ErrorBoundary
                key={teamId}
                fallback={(retry) => (
                  <div className="DetectionMap-config-notice">
                    <p>지도를 표시하는 중 문제가 발생했습니다.</p>
                    <p className="DetectionMap-config-notice-sub">
                      브라우저를 새로고침해도 계속되면 개발팀에 알려주세요.
                    </p>
                    <button
                      type="button"
                      className="DetectionMap-status-button"
                      onClick={retry}
                    >
                      다시 시도
                    </button>
                  </div>
                )}
              >
                <DetectionMapCanvas teamId={teamId} teams={teams} onSelectTeam={setTeamId} />
              </ErrorBoundary>
            )
          )}
        </main>
      </div>
    </div>
  );
}

interface DetectionMapCanvasProps {
  teamId: number;
  teams: TeamSummaryResponse[];
  onSelectTeam: (teamId: number) => void;
}

// 카카오맵 키가 있을 때만 마운트된다 — useKakaoLoader를 여기서만 부르므로, 키가 아예
// 없는 경우(가장 흔한 개발 초기 상태)는 실패할 스크립트 로드 자체를 시도하지 않는다.
function DetectionMapCanvas({ teamId, teams, onSelectTeam }: DetectionMapCanvasProps) {
  const [loading, loadError] = useKakaoLoader({ appkey: KAKAO_KEY });

  const [mode, setMode] = useState<MapMode>('marker');
  const [preset, setPreset] = useState<PeriodPreset>('all');
  const [speciesFilter, setSpeciesFilter] = useState('');

  const [speciesMap, setSpeciesMap] = useState<Record<string, SpeciesResponse>>({});
  const [observedSpecies, setObservedSpecies] = useState<SpeciesResponse[]>([]);

  const [bounds, setBounds] = useState<MapBounds | null>(null);
  const [mapCenter, setMapCenter] = useState(DEFAULT_CENTER);
  const [mapLevel, setMapLevel] = useState(DEFAULT_LEVEL);
  // 전국 히트맵 조회는 진입 시 딱 한 번만 — 사용자가 그 뒤 지도를 옮기면 다시 안 건드린다.
  const hotspotAppliedRef = useRef(false);

  const [markers, setMarkers] = useState<MapMarkerItem[]>([]);
  const [markersTruncated, setMarkersTruncated] = useState(false);
  const [heatCells, setHeatCells] = useState<HeatmapCell[]>([]);
  const [heatMax, setHeatMax] = useState(0);
  const [dataError, setDataError] = useState<string | null>(null);

  // 같은 위치의 마커를 묶는다 — groupKeyOf가 같으면 한 지점에서 나온 여러 종/시점의 탐지다.
  // (ES6 Map이 아니라 일반 객체를 쓴다 — 이 파일에서 Map은 이미 카카오맵 컴포넌트 이름이다.)
  const markerGroups = useMemo(() => {
    const groups: Record<string, MapMarkerItem[]> = {};
    markers.forEach((marker) => {
      const key = groupKeyOf(marker);
      const list = groups[key];
      if (list) list.push(marker);
      else groups[key] = [marker];
    });
    return Object.values(groups).map((list) =>
      [...list].sort((a, b) => (a.detectedAt < b.detectedAt ? 1 : -1))
    );
  }, [markers]);

  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [selectedIndex, setSelectedIndex] = useState(0);
  const selectedGroup = useMemo(
    () => markerGroups.find((group) => groupKeyOf(group[0]) === selectedKey) ?? null,
    [markerGroups, selectedKey]
  );
  const selectedMarker = selectedGroup?.[selectedIndex] ?? selectedGroup?.[0] ?? null;
  const selectedPos = selectedGroup ? { lat: selectedGroup[0].lat, lng: selectedGroup[0].lng } : null;

  const [selectedDetail, setSelectedDetail] = useState<DetectionDetailResponse | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [showFullModal, setShowFullModal] = useState(false);
  const selectedIdRef = useRef<number | null>(null);

  const selectedTeam = teams.find((team) => team.id === teamId) ?? null;

  // colorHex가 비어있는 종을 위한 폴백 팔레트 배정 순서 — 범례(관측된 종 목록)와 동일한
  // 순서를 마커에도 그대로 써야 같은 종이 항상 같은 색으로 보인다(Home/Stats와 동일 패턴).
  const speciesColorIndex = useMemo(() => {
    const map: Record<string, number> = {};
    observedSpecies.forEach((species, index) => {
      map[species.species] = index;
    });
    return map;
  }, [observedSpecies]);

  // 진입 시 전국 범위로 히트맵을 한 번 조회해 가장 많이 탐지된 지점으로 지도를 옮긴다.
  // 도(道) 단위인 기본 뷰에 실제 로봇 배치 지역이 안 들어올 수 있어, 뷰포트와 무관한
  // 고정 범위(KOREA_BOUNDS)로 따로 조회한다 — 화면에 보이는 마커/히트맵 조회(아래)와는 별개다.
  useEffect(() => {
    if (hotspotAppliedRef.current) return;
    let cancelled = false;
    const { from, to } = getPeriodRange(preset);

    getDetectionHeatmap({ teamId, ...KOREA_BOUNDS, from, to, precision: 3 })
      .then((res) => {
        if (cancelled || hotspotAppliedRef.current || res.cells.length === 0) return;
        const hottest = res.cells.reduce((best, cell) => (cell.count > best.count ? cell : best));
        setMapCenter({ lat: hottest.lat, lng: hottest.lng });
        setMapLevel(HOTSPOT_LEVEL);
        hotspotAppliedRef.current = true;
      })
      .catch(() => {});

    return () => {
      cancelled = true;
    };
    // preset은 최초 진입 시점 값(기본 전체 기간)만 쓴다 — 한 번만 실행되면 되는 초기 동작이라 의도적으로 뺐다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [teamId]);

  // 종 마스터 전체 — 마커 색상·이름·학명 조회용(0.8).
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

  // 이 팀이 실제로 관측한 종만 — 종 필터·마커 범례 옵션.
  useEffect(() => {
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

  const handleMapCreate = useCallback((map: kakao.maps.Map) => {
    setBounds(boundsFromMap(map));
  }, []);

  const handleIdle = useCallback((map: kakao.maps.Map) => {
    setBounds(boundsFromMap(map));
  }, []);

  // 화면 영역·기간·종 필터·모드가 바뀔 때마다 마커 또는 히트맵을 다시 받는다.
  // 두 API는 같은 WHERE를 공유하므로(5.9) 필터는 항상 같이 넘긴다.
  useEffect(() => {
    if (bounds === null) return;
    let cancelled = false;
    setDataError(null);

    const { from, to } = getPeriodRange(preset);
    const species = speciesFilter || undefined;

    if (mode === 'marker') {
      getDetectionMarkers({ teamId, ...bounds, from, to, species })
        .then((res) => {
          if (cancelled) return;
          setMarkers(res.items);
          setMarkersTruncated(res.truncated);
        })
        .catch((err: unknown) => {
          if (!cancelled) {
            setMarkers([]);
            setDataError(err instanceof Error ? err.message : '마커를 불러오지 못했습니다.');
          }
        });
    } else {
      getDetectionHeatmap({ teamId, ...bounds, from, to, species, precision: 4 })
        .then((res) => {
          if (cancelled) return;
          setHeatCells(res.cells);
          setHeatMax(res.maxCount);
        })
        .catch((err: unknown) => {
          if (!cancelled) {
            setHeatCells([]);
            setDataError(err instanceof Error ? err.message : '히트맵 데이터를 불러오지 못했습니다.');
          }
        });
    }

    return () => {
      cancelled = true;
    };
  }, [teamId, bounds, preset, speciesFilter, mode]);

  // 그룹(같은 지점의 마커 묶음)을 열면 항상 맨 앞(최신)부터 보여준다. 실제 상세 조회는
  // selectedMarker가 바뀔 때마다 아래 effect가 처리한다 — 여기서는 어떤 그룹의 몇 번째를
  // 보여줄지만 정한다(prev/next도 이 effect를 그대로 재사용한다).
  const handleMarkerClick = (group: MapMarkerItem[]) => {
    setSelectedKey(groupKeyOf(group[0]));
    setSelectedIndex(0);
    setShowFullModal(false);
  };

  const closePopup = () => {
    selectedIdRef.current = null;
    setSelectedKey(null);
    setSelectedIndex(0);
    setSelectedDetail(null);
  };

  const goToPrevInGroup = () => setSelectedIndex((index) => Math.max(0, index - 1));
  const goToNextInGroup = () =>
    setSelectedIndex((index) => Math.min((selectedGroup?.length ?? 1) - 1, index + 1));

  // selectedMarker(그룹 안에서 지금 보고 있는 항목)가 바뀔 때마다 상세를 다시 받는다 —
  // 마커를 새로 클릭할 때는 물론, prev/next로 그룹 안에서 넘길 때도 이 하나로 처리된다.
  useEffect(() => {
    if (!selectedMarker) {
      setSelectedDetail(null);
      return;
    }
    const markerId = selectedMarker.id;
    selectedIdRef.current = markerId;
    setSelectedDetail(null);
    setDetailLoading(true);

    getDetectionDetail(markerId)
      .then((detail) => {
        if (selectedIdRef.current === markerId) setSelectedDetail(detail);
      })
      .catch(() => {})
      .finally(() => {
        if (selectedIdRef.current === markerId) setDetailLoading(false);
      });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedMarker?.id]);

  if (loadError) {
    return (
      <div className="DetectionMap-config-notice">
        <p>카카오맵을 불러오지 못했습니다.</p>
        <p className="DetectionMap-config-notice-sub">
          API 키가 유효한지, 카카오 개발자 콘솔에 이 도메인이 등록돼 있는지 확인해주세요.
        </p>
      </div>
    );
  }

  if (loading) {
    return <div className="DetectionMap-status">지도를 불러오는 중...</div>;
  }

  return (
    <div className="DetectionMap-canvas">
      <Map
        center={mapCenter}
        level={mapLevel}
        className="DetectionMap-kakao"
        onCreate={handleMapCreate}
        onIdle={handleIdle}
        onClick={closePopup}
      >
        {mode === 'marker' &&
          markerGroups.map((group) => {
            const [top] = group;
            const isSelected = groupKeyOf(top) === selectedKey;
            return (
              <CustomOverlayMap
                key={groupKeyOf(top)}
                position={{ lat: top.lat, lng: top.lng }}
                clickable
                zIndex={isSelected ? 10 : 1}
              >
                <button
                  type="button"
                  className={`DetectionMap-marker${isSelected ? ' DetectionMap-marker--selected' : ''}`}
                  style={
                    isSelected
                      ? undefined
                      : {
                          background: getSpeciesColor(
                            speciesMap[top.species]?.colorHex,
                            speciesColorIndex[top.species] ?? 0
                          ),
                        }
                  }
                  onClick={() => handleMarkerClick(group)}
                  aria-label={
                    group.length > 1
                      ? `${formatSpeciesName(top.species, speciesMap)} 외 ${group.length - 1}건`
                      : formatSpeciesName(top.species, speciesMap)
                  }
                >
                  {group.length > 1 && (
                    <span className="DetectionMap-marker-badge">{group.length}</span>
                  )}
                </button>
              </CustomOverlayMap>
            );
          })}

        {mode === 'heatmap' &&
          heatCells.map((cell, index) => {
            const ratio = heatMax > 0 ? cell.count / heatMax : 0;
            const tier = ratio > 0.66 ? 'high' : ratio > 0.33 ? 'mid' : 'low';
            const size = 28 + ratio * 48;
            return (
              <CustomOverlayMap
                key={`${cell.lat}-${cell.lng}-${index}`}
                position={{ lat: cell.lat, lng: cell.lng }}
              >
                <div
                  className={`DetectionMap-heat-cell DetectionMap-heat-cell--${tier}`}
                  style={{ width: size, height: size }}
                  title={`${cell.count}건`}
                />
              </CustomOverlayMap>
            );
          })}

        {selectedPos && (
          <CustomOverlayMap position={selectedPos} clickable yAnchor={1} zIndex={20}>
            <div className="DetectionMap-popup">
              <button type="button" className="DetectionMap-popup-close" onClick={closePopup} aria-label="닫기">
                ×
              </button>
              {selectedGroup && selectedGroup.length > 1 && (
                <div className="DetectionMap-popup-nav">
                  <button
                    type="button"
                    className="DetectionMap-popup-nav-button"
                    onClick={goToPrevInGroup}
                    disabled={selectedIndex === 0}
                    aria-label="이전 탐지"
                  >
                    ‹
                  </button>
                  <span className="DetectionMap-popup-nav-count">
                    {selectedIndex + 1} / {selectedGroup.length}
                  </span>
                  <button
                    type="button"
                    className="DetectionMap-popup-nav-button"
                    onClick={goToNextInGroup}
                    disabled={selectedIndex === selectedGroup.length - 1}
                    aria-label="다음 탐지"
                  >
                    ›
                  </button>
                </div>
              )}
              {detailLoading || !selectedDetail ? (
                <p className="DetectionMap-popup-loading">불러오는 중...</p>
              ) : (
                <>
                  <div className="DetectionMap-popup-main">
                    <img
                      className="DetectionMap-popup-image"
                      src={selectedDetail.imageUrl}
                      alt={formatSpeciesName(selectedDetail.species, speciesMap)}
                    />
                    <div className="DetectionMap-popup-info">
                      <span className="DetectionMap-popup-species">
                        {formatSpeciesName(selectedDetail.species, speciesMap)}
                      </span>
                      {speciesMap[selectedDetail.species]?.scientificName && (
                        <span className="DetectionMap-popup-scientific">
                          {speciesMap[selectedDetail.species]?.scientificName}
                        </span>
                      )}
                      <span className="DetectionMap-popup-confidence">
                        {formatConfidence(selectedDetail.confidence)}
                      </span>
                    </div>
                  </div>
                  <div className="DetectionMap-popup-meta">
                    <span>{formatKstTime(selectedDetail.detectedAt)} KST</span>
                    <span>{selectedDetail.robotName}</span>
                  </div>
                  <button
                    type="button"
                    className="DetectionMap-popup-detail-button"
                    onClick={() => setShowFullModal(true)}
                  >
                    상세 보기
                  </button>
                </>
              )}
              <span className="DetectionMap-popup-tail" aria-hidden="true" />
            </div>
          </CustomOverlayMap>
        )}
      </Map>

      {markersTruncated && mode === 'marker' && (
        <div className="DetectionMap-warning">
          표시 한도(500건)를 초과했습니다 — 지도를 확대하면 더 정확히 보입니다
        </div>
      )}

      <div className="DetectionMap-filter-bar">
        <div className="DetectionMap-filter-left">
          <div className="DetectionMap-floating-button">
            {teams.length > 1 ? (
              <TeamSwitcher
                teams={teams}
                selectedTeamId={teamId}
                onSelect={onSelectTeam}
                className="DetectionMap-team-switcher"
              />
            ) : (
              selectedTeam && <span>{selectedTeam.name}</span>
            )}
          </div>

          <div className="DetectionMap-period-chips">
            {PERIOD_PRESETS.map((item) => (
              <button
                key={item.id}
                type="button"
                className={`DetectionMap-period-chip${
                  preset === item.id ? ' DetectionMap-period-chip--active' : ''
                }`}
                onClick={() => setPreset(item.id)}
              >
                {item.label}
              </button>
            ))}
          </div>

          <select
            className="DetectionMap-floating-select"
            value={speciesFilter}
            onChange={(event) => setSpeciesFilter(event.target.value)}
            aria-label="종 필터"
          >
            <option value="">모든 종</option>
            {observedSpecies.map((species) => (
              <option key={species.species} value={species.species}>
                {species.nameKo}
              </option>
            ))}
          </select>
        </div>

        <div className="DetectionMap-segment-toggle">
          <button
            type="button"
            className={`DetectionMap-segment${mode === 'marker' ? ' DetectionMap-segment--active' : ''}`}
            onClick={() => setMode('marker')}
          >
            마커
          </button>
          <button
            type="button"
            className={`DetectionMap-segment${mode === 'heatmap' ? ' DetectionMap-segment--active' : ''}`}
            onClick={() => setMode('heatmap')}
          >
            히트맵
          </button>
        </div>
      </div>

      <div className="DetectionMap-legend">
        {mode === 'marker' ? (
          <>
            <h3 className="DetectionMap-legend-title">범례 (종)</h3>
            {observedSpecies.length === 0 ? (
              <p className="DetectionMap-legend-empty">표시할 종이 없습니다.</p>
            ) : (
              <ul className="DetectionMap-legend-list">
                {observedSpecies.map((species, index) => (
                  <li key={species.species} className="DetectionMap-legend-item">
                    <span
                      className="DetectionMap-legend-dot"
                      style={{ background: getSpeciesColor(species.colorHex, index) }}
                    />
                    {species.nameKo}
                  </li>
                ))}
              </ul>
            )}
          </>
        ) : (
          <>
            <h3 className="DetectionMap-legend-title">범례 (밀도)</h3>
            <ul className="DetectionMap-legend-list">
              <li className="DetectionMap-legend-item">
                <span className="DetectionMap-legend-dot DetectionMap-legend-dot--high" />
                높음
              </li>
              <li className="DetectionMap-legend-item">
                <span className="DetectionMap-legend-dot DetectionMap-legend-dot--mid" />
                중간
              </li>
              <li className="DetectionMap-legend-item">
                <span className="DetectionMap-legend-dot DetectionMap-legend-dot--low" />
                낮음
              </li>
            </ul>
          </>
        )}
      </div>

      {dataError && <p className="DetectionMap-error">{dataError}</p>}

      {showFullModal && selectedDetail && (
        <DetectionModal
          summary={toSummaryLike(selectedDetail)}
          speciesMap={speciesMap}
          teamId={teamId}
          onClose={() => setShowFullModal(false)}
          onSpeciesCreated={refreshSpeciesMap}
        />
      )}
    </div>
  );
}

export default DetectionMap;
