import { useEffect, useMemo, useRef, useState } from 'react';
import { createSpecies, updateSpeciesName, SpeciesApiError, SpeciesResponse } from '../api/species';
import './SpeciesPicker.css';

interface SpeciesPickerProps {
  options: SpeciesResponse[];
  value: string;
  onSelect: (code: string) => void;
  // 종을 새로 만들거나(POST) 이름 없는 기존 종에 한글 이름을 붙이면(PUT) 그 결과를
  // 부모(DetectionModal)에 알려 목록에 즉시 반영하고 전역 종 마스터 캐시도 갱신시킨다.
  onUpsert: (species: SpeciesResponse) => void;
  disabled?: boolean;
}

// 자동 등록(검수 정정/Core AI 수신)은 label_ko에 code를 그대로 복사해 넣는다
// (SpeciesMapper.xml insertIfAbsent) — 그래서 이 둘이 같으면 "아직 한글 이름이 없다"는 뜻이다.
function isUnnamed(species: SpeciesResponse): boolean {
  return species.nameKo === species.species;
}

function SpeciesPicker({ options, value, onSelect, onUpsert, disabled }: SpeciesPickerProps) {
  const [isOpen, setIsOpen] = useState(false);
  const [search, setSearch] = useState('');
  const [mode, setMode] = useState<'list' | 'add' | 'naming'>('list');

  const [addCode, setAddCode] = useState('');
  const [addNameKo, setAddNameKo] = useState('');
  const [addBusy, setAddBusy] = useState(false);
  const [addError, setAddError] = useState<string | null>(null);

  const [namingTarget, setNamingTarget] = useState<string | null>(null);
  const [namingValue, setNamingValue] = useState('');
  const [namingBusy, setNamingBusy] = useState(false);
  const [namingError, setNamingError] = useState<string | null>(null);

  const rootRef = useRef<HTMLDivElement>(null);
  const panelRef = useRef<HTMLDivElement>(null);

  // 패널은 트리거 아래에 절대 위치로 펼쳐진다 — 모달 스크롤 위치에 따라 화면 밖으로
  // 나가 있을 수 있으니, 열릴 때 패널 전체가 보이도록 스스로 스크롤을 당긴다.
  useEffect(() => {
    if (isOpen) {
      panelRef.current?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    }
  }, [isOpen]);

  useEffect(() => {
    if (!isOpen) return;
    const handleClickOutside = (event: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(event.target as Node)) {
        setIsOpen(false);
      }
    };
    document.addEventListener('mousedown', handleClickOutside);
    return () => document.removeEventListener('mousedown', handleClickOutside);
  }, [isOpen]);

  const selected = options.find((option) => option.species === value);

  const filteredOptions = useMemo(() => {
    const term = search.trim().toLowerCase();
    if (!term) return options;
    return options.filter(
      (option) => option.nameKo.toLowerCase().includes(term) || option.species.toLowerCase().includes(term)
    );
  }, [options, search]);

  const resetSubforms = () => {
    setMode('list');
    setSearch('');
    setAddCode('');
    setAddNameKo('');
    setAddError(null);
    setNamingTarget(null);
    setNamingValue('');
    setNamingError(null);
  };

  const closePanel = () => {
    setIsOpen(false);
    resetSubforms();
  };

  const handleSelect = (code: string) => {
    onSelect(code);
    closePanel();
  };

  const handleOpenNaming = (code: string) => {
    setMode('naming');
    setNamingTarget(code);
    setNamingValue('');
    setNamingError(null);
  };

  const handleSubmitNaming = () => {
    const nameKo = namingValue.trim();
    if (!namingTarget || !nameKo) return;

    setNamingBusy(true);
    setNamingError(null);

    updateSpeciesName(namingTarget, nameKo)
      .then((result) => {
        onUpsert(result);
        handleSelect(result.species);
      })
      .catch((err: unknown) => {
        setNamingError(err instanceof Error ? err.message : '한글 이름을 저장하지 못했습니다.');
      })
      .finally(() => setNamingBusy(false));
  };

  const handleSubmitAdd = () => {
    const code = addCode.trim();
    const nameKo = addNameKo.trim();
    if (!code || !nameKo) return;

    setAddBusy(true);
    setAddError(null);

    createSpecies({ code, nameKo })
      .catch((err: unknown) => {
        // 이미 등록된 코드(대개 자동 등록으로 이름만 없는 상태)면 새로 만드는 대신 이름을 채운다.
        if (err instanceof SpeciesApiError && err.code === 'DUPLICATE_SPECIES_CODE') {
          return updateSpeciesName(code, nameKo);
        }
        throw err;
      })
      .then((result) => {
        onUpsert(result);
        handleSelect(result.species);
      })
      .catch((err: unknown) => {
        setAddError(err instanceof Error ? err.message : '종을 추가하지 못했습니다.');
      })
      .finally(() => setAddBusy(false));
  };

  return (
    <div className="SpeciesPicker" ref={rootRef}>
      <button
        type="button"
        className="SpeciesPicker-trigger"
        disabled={disabled}
        onClick={() => setIsOpen((open) => !open)}
        aria-haspopup="listbox"
        aria-expanded={isOpen}
      >
        <span className={selected ? '' : 'SpeciesPicker-placeholder'}>{selected ? selected.nameKo : '종 선택'}</span>
        <span className="SpeciesPicker-caret" aria-hidden="true">
          ▾
        </span>
      </button>

      {isOpen && (
        <div className="SpeciesPicker-panel" role="listbox" ref={panelRef}>
          {mode === 'list' && (
            <>
              <input
                type="text"
                className="SpeciesPicker-search"
                placeholder="종 검색"
                value={search}
                onChange={(event) => setSearch(event.target.value)}
                autoFocus
                aria-label="종 검색"
              />
              <ul className="SpeciesPicker-list">
                {filteredOptions.map((option) => (
                  <li key={option.species} className="SpeciesPicker-item">
                    <button
                      type="button"
                      className="SpeciesPicker-item-select"
                      onClick={() => handleSelect(option.species)}
                    >
                      {option.nameKo}
                      {isUnnamed(option) && <span className="SpeciesPicker-badge">이름 없음</span>}
                    </button>
                    {isUnnamed(option) && (
                      <button
                        type="button"
                        className="SpeciesPicker-item-name"
                        onClick={() => handleOpenNaming(option.species)}
                      >
                        이름 설정
                      </button>
                    )}
                  </li>
                ))}
                {filteredOptions.length === 0 && (
                  <li className="SpeciesPicker-empty">검색 결과가 없습니다.</li>
                )}
              </ul>
              <button type="button" className="SpeciesPicker-addTrigger" onClick={() => setMode('add')}>
                + 종 추가
              </button>
            </>
          )}

          {mode === 'add' && (
            <div className="SpeciesPicker-form">
              <input
                type="text"
                value={addCode}
                onChange={(event) => setAddCode(event.target.value)}
                placeholder="영문 코드 (예: water_deer)"
                maxLength={100}
                disabled={addBusy}
                autoFocus
                aria-label="새 종 영문 코드"
              />
              <input
                type="text"
                value={addNameKo}
                onChange={(event) => setAddNameKo(event.target.value)}
                placeholder="한글 이름 (예: 고라니)"
                maxLength={100}
                disabled={addBusy}
                aria-label="새 종 한글 이름"
              />
              {addError && <p className="SpeciesPicker-error">{addError}</p>}
              <div className="SpeciesPicker-form-actions">
                <button type="button" disabled={addBusy} onClick={() => setMode('list')}>
                  취소
                </button>
                <button
                  type="button"
                  className="SpeciesPicker-form-submit"
                  disabled={addBusy || !addCode.trim() || !addNameKo.trim()}
                  onClick={handleSubmitAdd}
                >
                  {addBusy ? '추가 중...' : '추가'}
                </button>
              </div>
            </div>
          )}

          {mode === 'naming' && (
            <div className="SpeciesPicker-form">
              <p className="SpeciesPicker-form-code">코드: {namingTarget}</p>
              <input
                type="text"
                value={namingValue}
                onChange={(event) => setNamingValue(event.target.value)}
                placeholder="한글 이름 (예: 고라니)"
                maxLength={100}
                disabled={namingBusy}
                autoFocus
                aria-label="한글 이름"
              />
              {namingError && <p className="SpeciesPicker-error">{namingError}</p>}
              <div className="SpeciesPicker-form-actions">
                <button type="button" disabled={namingBusy} onClick={() => setMode('list')}>
                  취소
                </button>
                <button
                  type="button"
                  className="SpeciesPicker-form-submit"
                  disabled={namingBusy || !namingValue.trim()}
                  onClick={handleSubmitNaming}
                >
                  {namingBusy ? '저장 중...' : '저장'}
                </button>
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

export default SpeciesPicker;
