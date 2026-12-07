import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Map, CustomOverlayMap, useKakaoLoader } from 'react-kakao-maps-sdk';
import { getDetectionHeatmap, HeatmapCell, MapBounds } from '../api/map';
import { getLast7DaysRange } from '../utils/period';
import './DetectionHeatmapPreview.css';

const KAKAO_KEY = process.env.REACT_APP_KAKAO_MAP_KEY ?? '';
// DetectionMap(/map)과 같은 기본 중심 — 실제 로봇 배치 지역 예시(설악산·지리산권).
// level은 /map의 13(도 단위)보다 훨씬 좁게 — 홈 위젯은 작은 영역이라 시/군 단위로 확대해서 보여준다.
const DEFAULT_CENTER = { lat: 36.5, lng: 127.8 };
const DEFAULT_LEVEL = 8;
const MIN_LEVEL = 1;
const MAX_LEVEL = 14;

// 위성(HYBRID = 스카이뷰 + 레이블) / 지형(ROADMAP = 기본 지도) 두 가지만 노출한다 —
// 오버레이 전용 값(TRAFFIC 등)은 베이스 지도 타입이 아니라 여기서 다루지 않는다.
type LayerType = 'ROADMAP' | 'HYBRID';

interface DetectionHeatmapPreviewProps {
  teamId: number;
}

function PlusIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <path d="M7 2V12M2 7H12" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
    </svg>
  );
}

function MinusIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <path d="M2 7H12" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
    </svg>
  );
}

function TerrainIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <path
        d="M1 11L5 4.5L7.3 8L8.7 6L13 11H1Z"
        stroke="currentColor"
        strokeWidth="1.3"
        strokeLinejoin="round"
      />
    </svg>
  );
}

function SatelliteIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <rect x="1.5" y="1.5" width="11" height="11" rx="2" stroke="currentColor" strokeWidth="1.3" />
      <path d="M1.5 5.2H12.5M5.2 1.5V12.5" stroke="currentColor" strokeWidth="1.1" />
    </svg>
  );
}

function boundsFromMap(map: kakao.maps.Map): MapBounds {
  const bounds = map.getBounds();
  const sw = bounds.getSouthWest();
  const ne = bounds.getNorthEast();
  return { minLat: sw.getLat(), maxLat: ne.getLat(), minLng: sw.getLng(), maxLng: ne.getLng() };
}

// 개요 홈의 "실시간 탐지 현황 지도" 자리 — 로봇 실시간 위치는 MQTT GPS 구독이 아직
// 없어서 못 채우지만(api/robot.ts 참고), 탐지 위치는 이미 쌓이고 있으니 /map 페이지가
// 쓰는 히트맵 API(API_SPEC 5.9)를 그대로 재사용해 "최근 7일간 어디서 많이 잡혔는지"를 보여준다.
function DetectionHeatmapPreview({ teamId }: DetectionHeatmapPreviewProps) {
  const navigate = useNavigate();
  const [loading, loadError] = useKakaoLoader({ appkey: KAKAO_KEY });

  const [center, setCenter] = useState(DEFAULT_CENTER);
  const [bounds, setBounds] = useState<MapBounds | null>(null);
  const [cells, setCells] = useState<HeatmapCell[]>([]);
  const [maxCount, setMaxCount] = useState(0);
  const [level, setLevel] = useState(DEFAULT_LEVEL);
  const [layerType, setLayerType] = useState<LayerType>('ROADMAP');
  const mapRef = useRef<kakao.maps.Map | null>(null);

  const handleMapCreate = useCallback((map: kakao.maps.Map) => {
    mapRef.current = map;
    setBounds(boundsFromMap(map));
  }, []);

  const handleIdle = useCallback((map: kakao.maps.Map) => {
    setBounds(boundsFromMap(map));
  }, []);

  const handleZoomChanged = useCallback((map: kakao.maps.Map) => {
    setLevel(map.getLevel());
  }, []);

  // 우상단 미니 툴 패널 — 줌·레이어 전환은 지도 인스턴스에 직접 반영하고, level state는
  // Map의 controlled level prop과 맞춰 재렌더 시 값이 어긋나지 않게 한다.
  const zoomIn = () => {
    const map = mapRef.current;
    if (!map) return;
    const next = Math.max(MIN_LEVEL, map.getLevel() - 1);
    map.setLevel(next);
    setLevel(next);
  };

  const zoomOut = () => {
    const map = mapRef.current;
    if (!map) return;
    const next = Math.min(MAX_LEVEL, map.getLevel() + 1);
    map.setLevel(next);
    setLevel(next);
  };

  // 고정 좌표(설악산 예시)는 실제 배치 지역과 다를 수 있어 엉뚱한 곳이 확대되는 문제가
  // 있었다 — 지도 범위와 무관하게 전체(지구 전체 bbox)를 한 번 굵게 훑어서 건수가 가장
  // 많은 칸을 찾고, 그 위치로 지도를 옮긴다. 아래 bounds effect가 그 지점 기준으로
  // 다시 정밀 조회한다.
  useEffect(() => {
    let cancelled = false;
    const { from, to } = getLast7DaysRange();

    getDetectionHeatmap({
      teamId,
      minLat: -85,
      maxLat: 85,
      minLng: -180,
      maxLng: 180,
      from,
      to,
      precision: 2,
    })
      .then((res) => {
        if (cancelled || res.cells.length === 0) return;
        const hottest = res.cells.reduce((max, cell) => (cell.count > max.count ? cell : max));
        setCenter({ lat: hottest.lat, lng: hottest.lng });
      })
      .catch(() => {});

    return () => {
      cancelled = true;
    };
  }, [teamId]);

  useEffect(() => {
    if (bounds === null) return;
    let cancelled = false;
    const { from, to } = getLast7DaysRange();

    getDetectionHeatmap({ teamId, ...bounds, from, to, precision: 4 })
      .then((res) => {
        if (cancelled) return;
        setCells(res.cells);
        setMaxCount(res.maxCount);
      })
      .catch(() => {
        if (!cancelled) {
          setCells([]);
          setMaxCount(0);
        }
      });

    return () => {
      cancelled = true;
    };
  }, [teamId, bounds]);

  if (loadError) {
    return (
      <div className="DetectionHeatmapPreview-status">카카오맵을 불러오지 못했습니다.</div>
    );
  }

  if (loading) {
    return <div className="DetectionHeatmapPreview-status">지도를 불러오는 중...</div>;
  }

  return (
    <div className="DetectionHeatmapPreview">
      <Map
        center={center}
        level={level}
        mapTypeId={layerType}
        className="DetectionHeatmapPreview-kakao"
        onCreate={handleMapCreate}
        onIdle={handleIdle}
        onZoomChanged={handleZoomChanged}
      >
        {cells.map((cell, index) => {
          const ratio = maxCount > 0 ? cell.count / maxCount : 0;
          const tier = ratio > 0.66 ? 'high' : ratio > 0.33 ? 'mid' : 'low';
          const size = 24 + ratio * 40;
          return (
            <CustomOverlayMap
              key={`${cell.lat}-${cell.lng}-${index}`}
              position={{ lat: cell.lat, lng: cell.lng }}
            >
              <div
                className={`DetectionHeatmapPreview-cell DetectionHeatmapPreview-cell--${tier}`}
                style={{ width: size, height: size }}
                title={`${cell.count}건`}
              />
            </CustomOverlayMap>
          );
        })}
      </Map>

      {/* 우상단 미니 툴 패널 — 반투명 카드에 줌·레이어(지형/위성) 전환을 모은 전문 도구풍 UI. */}
      <div className="DetectionHeatmapPreview-controls">
        <div className="DetectionHeatmapPreview-control-group">
          <button
            type="button"
            className="DetectionHeatmapPreview-control-button"
            onClick={zoomIn}
            disabled={level <= MIN_LEVEL}
            aria-label="지도 확대"
          >
            <PlusIcon />
          </button>
          <button
            type="button"
            className="DetectionHeatmapPreview-control-button"
            onClick={zoomOut}
            disabled={level >= MAX_LEVEL}
            aria-label="지도 축소"
          >
            <MinusIcon />
          </button>
        </div>
        <div className="DetectionHeatmapPreview-control-group">
          <button
            type="button"
            className={
              layerType === 'ROADMAP'
                ? 'DetectionHeatmapPreview-control-button DetectionHeatmapPreview-control-button--active'
                : 'DetectionHeatmapPreview-control-button'
            }
            onClick={() => setLayerType('ROADMAP')}
            aria-pressed={layerType === 'ROADMAP'}
            aria-label="지형 지도"
            title="지형"
          >
            <TerrainIcon />
          </button>
          <button
            type="button"
            className={
              layerType === 'HYBRID'
                ? 'DetectionHeatmapPreview-control-button DetectionHeatmapPreview-control-button--active'
                : 'DetectionHeatmapPreview-control-button'
            }
            onClick={() => setLayerType('HYBRID')}
            aria-pressed={layerType === 'HYBRID'}
            aria-label="위성 지도"
            title="위성"
          >
            <SatelliteIcon />
          </button>
        </div>
      </div>

      {cells.length === 0 && (
        <div className="DetectionHeatmapPreview-empty">최근 7일간 감지 내역이 없습니다.</div>
      )}

      <button
        type="button"
        className="DetectionHeatmapPreview-link"
        onClick={() => navigate('/map')}
      >
        지도에서 보기
      </button>
    </div>
  );
}

export default DetectionHeatmapPreview;
