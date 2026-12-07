import { useEffect, useRef, useState } from 'react';
import {
  getDetectionDetail,
  verifyDetection,
  DetectionDetailResponse,
  DetectionSummaryResponse,
  VerificationStatus,
} from '../api/detection';
import { createIndividual } from '../api/individuals';
import { SpeciesResponse } from '../api/species';
import { formatConfidence, formatDuration, formatKstTime, formatSpeciesName } from '../utils/format';
import SpeciesPicker from './SpeciesPicker';
import './DetectionModal.css';

export const VERIFICATION_LABEL: Record<VerificationStatus, string> = {
  UNVERIFIED: '검수 대기',
  VERIFIED: '검수완료',
  CORRECTED: '종 수정',
  FALSE_POSITIVE: '오탐',
};

interface DetectionModalProps {
  summary: DetectionSummaryResponse;
  speciesMap: Record<string, SpeciesResponse>;
  teamId: number;
  onClose: () => void;
  // 종 정정(CORRECTED)이 마스터에 없는 새 종을 자동 등록시켰을 때, 앱이 시작 시 캐시해둔
  // 종 마스터를 다시 받아오라고 부모에게 알려주는 훅(API_SPEC 5.4 speciesCreated).
  onSpeciesCreated?: () => void;
  // 검수완료/종정정/오탐 처리가 성공하면 부모(목록)에 알려 뒤 리스트의 배지·종 이름·
  // 총 건수를 최신화시킨다 — 이 모달 안의 detail state만 갱신하고 끝나면 목록이 낡은 채로 남는다.
  onVerified?: () => void;
}

// 목록 클릭 시 이미 갖고 있는 summary로 먼저 그리고, 상세(5.3)는 검수자·관측 시간처럼
// 목록에 없는 필드를 채우려고 뒤이어 한 번 더 받는다 — 그래서 로딩 중에도 빈 화면이 아니다.
function DetectionModal({
  summary,
  speciesMap,
  teamId,
  onClose,
  onSpeciesCreated,
  onVerified,
}: DetectionModalProps) {
  const [detail, setDetail] = useState<DetectionDetailResponse | null>(null);
  const [detailError, setDetailError] = useState<string | null>(null);

  // 개체 지정(API_SPEC 6장) — Core AI가 individualId를 안 주는 지금은 이 폼이
  // 개체가 생기는 유일한 경로다. 이미 지정돼 있으면(detail.individual) 폼 대신 값만 보여준다.
  const [individualNickname, setIndividualNickname] = useState('');
  const [registeringIndividual, setRegisteringIndividual] = useState(false);
  const [registerError, setRegisterError] = useState<string | null>(null);

  // 검수(API_SPEC 5.4) — 개체 지정과 완전히 별개의 필드다. 종 정정만 입력 폼이 필요해서
  // showCorrection으로 그 서브폼만 따로 연다.
  const [verifying, setVerifying] = useState(false);
  const [verifyError, setVerifyError] = useState<string | null>(null);
  const [showCorrection, setShowCorrection] = useState(false);
  const [correctionSpecies, setCorrectionSpecies] = useState('');
  // SpeciesPicker에서 새로 추가하거나(POST) 이름을 붙인(PUT) 종 — 부모의 speciesMap이
  // onSpeciesCreated로 갱신되기 전에도 드롭다운에 바로 보이도록 로컬에 얹어 둔다.
  const [extraSpecies, setExtraSpecies] = useState<Record<string, SpeciesResponse>>({});
  const correctionFormRef = useRef<HTMLDivElement>(null);

  // "종 정정" 클릭으로 폼이 아래에 새로 펼쳐지면 모달 스크롤 위치는 그대로라 폼이
  // 화면 밖에 있을 수 있다 — 사용자가 다시 스크롤하지 않도록 펼쳐진 폼을 직접 비춘다.
  useEffect(() => {
    if (showCorrection) {
      correctionFormRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
    }
  }, [showCorrection]);

  useEffect(() => {
    let cancelled = false;
    setDetail(null);
    setDetailError(null);

    getDetectionDetail(summary.id)
      .then((res) => {
        if (!cancelled) setDetail(res);
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          setDetailError(err instanceof Error ? err.message : '추가 정보를 불러오지 못했습니다.');
        }
      });

    return () => {
      cancelled = true;
    };
  }, [summary.id]);

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    document.addEventListener('keydown', handleKeyDown);
    return () => document.removeEventListener('keydown', handleKeyDown);
  }, [onClose]);

  // 검수로 종이 정정되면 detail이 최신값을 갖는다 — summary(prop)는 목록 클릭 시점의
  // 스냅샷이라 갱신되지 않으므로, 있으면 detail을 우선한다.
  const effectiveSpecies = detail?.species ?? summary.species;
  const effectiveOriginalSpecies = detail?.originalSpecies ?? summary.originalSpecies;
  const effectiveVerificationStatus = detail?.verificationStatus ?? summary.verificationStatus;

  const speciesName = formatSpeciesName(effectiveSpecies, speciesMap);
  const scientificName = speciesMap[effectiveSpecies]?.scientificName;
  const originalSpeciesName = effectiveOriginalSpecies
    ? formatSpeciesName(effectiveOriginalSpecies, speciesMap)
    : null;

  // 한글 이름으로 찾기 쉽게 가나다순으로 — 정정 폼의 SpeciesPicker 목록.
  const speciesOptions = Object.values({ ...speciesMap, ...extraSpecies }).sort((a, b) =>
    a.nameKo.localeCompare(b.nameKo, 'ko')
  );

  const handleSpeciesUpsert = (species: SpeciesResponse) => {
    setExtraSpecies((current) => ({ ...current, [species.species]: species }));
    onSpeciesCreated?.();
  };

  const handleRegisterIndividual = () => {
    setRegisteringIndividual(true);
    setRegisterError(null);

    createIndividual({
      teamId,
      species: effectiveSpecies,
      nickname: individualNickname.trim() || undefined,
      detectionId: summary.id,
    })
      .then((individual) => {
        setDetail((current) =>
          current
            ? {
                ...current,
                individual: { id: individual.id, label: individual.label, nickname: individual.nickname },
              }
            : current
        );
        setIndividualNickname('');
      })
      .catch((err: unknown) => {
        setRegisterError(err instanceof Error ? err.message : '개체 등록에 실패했습니다.');
      })
      .finally(() => setRegisteringIndividual(false));
  };

  const applyVerification = (result: {
    verificationStatus: VerificationStatus;
    species: string;
    originalSpecies: string;
    verifiedBy: { id: number; name: string } | null;
    verifiedAt: string | null;
  }) => {
    setDetail((current) =>
      current
        ? {
            ...current,
            verificationStatus: result.verificationStatus,
            species: result.species,
            originalSpecies: result.originalSpecies,
            verifiedBy: result.verifiedBy,
            verifiedAt: result.verifiedAt,
          }
        : current
    );
  };

  const handleVerify = (status: 'VERIFIED' | 'FALSE_POSITIVE') => {
    setVerifying(true);
    setVerifyError(null);

    verifyDetection(summary.id, { status })
      .then((result) => {
        applyVerification(result);
        setShowCorrection(false);
        onVerified?.();
      })
      .catch((err: unknown) => {
        setVerifyError(err instanceof Error ? err.message : '검수 처리에 실패했습니다.');
      })
      .finally(() => setVerifying(false));
  };

  const handleOpenCorrection = () => {
    setCorrectionSpecies('');
    setVerifyError(null);
    setShowCorrection(true);
  };

  const handleSubmitCorrection = () => {
    const species = correctionSpecies;
    if (!species) return;

    setVerifying(true);
    setVerifyError(null);

    verifyDetection(summary.id, { status: 'CORRECTED', species })
      .then((result) => {
        applyVerification(result);
        setShowCorrection(false);
        setCorrectionSpecies('');
        if (result.speciesCreated) onSpeciesCreated?.();
        onVerified?.();
      })
      .catch((err: unknown) => {
        setVerifyError(err instanceof Error ? err.message : '종 정정에 실패했습니다.');
      })
      .finally(() => setVerifying(false));
  };

  return (
    <div className="DetectionModal-backdrop" onClick={onClose}>
      <div
        className="DetectionModal-card"
        role="dialog"
        aria-modal="true"
        aria-label={`${speciesName} 탐지 상세`}
        onClick={(event) => event.stopPropagation()}
      >
        <button type="button" className="DetectionModal-close" onClick={onClose} aria-label="닫기">
          ×
        </button>

        <img className="DetectionModal-image" src={summary.imageUrl} alt={`${speciesName} 탐지 이미지`} />

        <div className="DetectionModal-body">
          <div className="DetectionModal-header">
            <div className="DetectionModal-title">
              <h2 className="DetectionModal-species">{speciesName}</h2>
              {scientificName && <p className="DetectionModal-scientific">{scientificName}</p>}
            </div>
            <span
              className={`DetectionModal-status DetectionModal-status--${effectiveVerificationStatus.toLowerCase()}`}
            >
              {VERIFICATION_LABEL[effectiveVerificationStatus]}
            </span>
          </div>

          {originalSpeciesName && originalSpeciesName !== speciesName && (
            <p className="DetectionModal-correction">
              AI 판정: {originalSpeciesName} → {speciesName}
            </p>
          )}

          <dl className="DetectionModal-fields">
            <div className="DetectionModal-field">
              <dt>신뢰도</dt>
              <dd>{formatConfidence(summary.confidence)}</dd>
            </div>
            <div className="DetectionModal-field">
              <dt>로봇</dt>
              <dd>{summary.robotName}</dd>
            </div>
            <div className="DetectionModal-field">
              <dt>탐지 시각</dt>
              <dd>{formatKstTime(summary.detectedAt)}</dd>
            </div>
            <div className="DetectionModal-field">
              <dt>위치</dt>
              <dd>
                {summary.lat.toFixed(5)}, {summary.lng.toFixed(5)}
              </dd>
            </div>
            {summary.temperature !== null && (
              <div className="DetectionModal-field">
                <dt>온도</dt>
                <dd>{summary.temperature}°C</dd>
              </div>
            )}
            {summary.humidity !== null && (
              <div className="DetectionModal-field">
                <dt>습도</dt>
                <dd>{summary.humidity}%</dd>
              </div>
            )}
            {detail?.durationMs != null && (
              <div className="DetectionModal-field">
                <dt>관측 시간</dt>
                <dd>{formatDuration(detail.durationMs)}</dd>
              </div>
            )}
            {detail?.detectionConfidence != null && (
              <div className="DetectionModal-field">
                <dt>동물 탐지 확률</dt>
                <dd>{formatConfidence(detail.detectionConfidence)}</dd>
              </div>
            )}
            {detail?.verifiedBy && (
              <div className="DetectionModal-field">
                <dt>검수자</dt>
                <dd>
                  {detail.verifiedBy.name} · {formatKstTime(detail.verifiedAt)}
                </dd>
              </div>
            )}
          </dl>

          {detail && (
            <div className="DetectionModal-verify">
              <span className="DetectionModal-verify-label">검수</span>
              {!showCorrection ? (
                <div className="DetectionModal-verify-actions">
                  <button
                    type="button"
                    className="DetectionModal-verify-button DetectionModal-verify-button--verified"
                    disabled={verifying}
                    onClick={() => handleVerify('VERIFIED')}
                  >
                    검수완료
                  </button>
                  <button
                    type="button"
                    className="DetectionModal-verify-button"
                    disabled={verifying}
                    onClick={handleOpenCorrection}
                  >
                    종 정정
                  </button>
                  <button
                    type="button"
                    className="DetectionModal-verify-button DetectionModal-verify-button--false-positive"
                    disabled={verifying}
                    onClick={() => handleVerify('FALSE_POSITIVE')}
                  >
                    오탐
                  </button>
                </div>
              ) : (
                <div className="DetectionModal-correction-form" ref={correctionFormRef}>
                  <SpeciesPicker
                    options={speciesOptions}
                    value={correctionSpecies}
                    onSelect={setCorrectionSpecies}
                    onUpsert={handleSpeciesUpsert}
                    disabled={verifying}
                  />
                  <div className="DetectionModal-correction-actions">
                    <button
                      type="button"
                      className="DetectionModal-correction-cancel"
                      disabled={verifying}
                      onClick={() => setShowCorrection(false)}
                    >
                      취소
                    </button>
                    <button
                      type="button"
                      disabled={verifying || !correctionSpecies}
                      onClick={handleSubmitCorrection}
                    >
                      {verifying ? '처리 중...' : '정정 확정'}
                    </button>
                  </div>
                </div>
              )}
              {verifyError && (
                <p className="DetectionModal-note DetectionModal-note--error">{verifyError}</p>
              )}
            </div>
          )}

          {detail && (
            <div className="DetectionModal-individual">
              <span className="DetectionModal-individual-label">개체</span>
              {detail.individual ? (
                <span className="DetectionModal-individual-value">
                  {detail.individual.label}
                  {detail.individual.nickname ? ` (${detail.individual.nickname})` : ''}
                </span>
              ) : (
                <div className="DetectionModal-individual-form">
                  <input
                    type="text"
                    value={individualNickname}
                    onChange={(event) => setIndividualNickname(event.target.value)}
                    placeholder="별명 (선택)"
                    maxLength={100}
                    disabled={registeringIndividual}
                    aria-label="개체 별명"
                  />
                  <button
                    type="button"
                    disabled={registeringIndividual}
                    onClick={handleRegisterIndividual}
                  >
                    {registeringIndividual ? '등록 중...' : '새 개체로 등록'}
                  </button>
                </div>
              )}
              {registerError && (
                <p className="DetectionModal-note DetectionModal-note--error">{registerError}</p>
              )}
            </div>
          )}

          {!detail && !detailError && <p className="DetectionModal-note">추가 정보를 불러오는 중...</p>}
          {detailError && <p className="DetectionModal-note DetectionModal-note--error">{detailError}</p>}
        </div>
      </div>
    </div>
  );
}

export default DetectionModal;
