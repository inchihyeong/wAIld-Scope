import { useEffect, useRef, useState } from 'react';
import { TeamSummaryResponse } from '../api/team';
import './TeamSwitcher.css';

interface TeamSwitcherProps {
  teams: TeamSummaryResponse[];
  selectedTeamId: number | null;
  onSelect: (teamId: number) => void;
  className?: string;
}

// 여러 팀에 속한 사용자를 위한 팀 전환 드롭다운. 팀이 1개면 전환할 게 없으니
// 아무것도 그리지 않는다 — 호출하는 페이지가 이 경우 팀 이름을 직접 그린다.
function TeamSwitcher({ teams, selectedTeamId, onSelect, className }: TeamSwitcherProps) {
  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!menuOpen) return;

    const handlePointerDown = (event: MouseEvent) => {
      if (!menuRef.current?.contains(event.target as Node)) {
        setMenuOpen(false);
      }
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setMenuOpen(false);
    };

    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, [menuOpen]);

  if (teams.length <= 1) return null;

  const selectedTeam = teams.find((team) => team.id === selectedTeamId) ?? null;

  const handleSelect = (teamId: number) => {
    setMenuOpen(false);
    if (teamId !== selectedTeamId) onSelect(teamId);
  };

  return (
    <div className={className ? `TeamSwitcher ${className}` : 'TeamSwitcher'} ref={menuRef}>
      <button
        type="button"
        className="TeamSwitcher-button"
        aria-haspopup="listbox"
        aria-expanded={menuOpen}
        onClick={() => setMenuOpen((open) => !open)}
      >
        {selectedTeam?.name ?? ''}
        <svg
          className="TeamSwitcher-caret"
          width="10"
          height="6"
          viewBox="0 0 10 6"
          fill="none"
          aria-hidden="true"
        >
          <path
            d="M1 1L5 5L9 1"
            stroke="currentColor"
            strokeWidth="1.5"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </svg>
      </button>
      {menuOpen && (
        <ul className="TeamSwitcher-menu" role="listbox">
          {teams.map((team) => (
            <li key={team.id} role="option" aria-selected={team.id === selectedTeamId}>
              <button
                type="button"
                className={`TeamSwitcher-item${
                  team.id === selectedTeamId ? ' TeamSwitcher-item--active' : ''
                }`}
                onClick={() => handleSelect(team.id)}
              >
                <span className="TeamSwitcher-item-name">{team.name}</span>
                <span
                  className={`TeamSwitcher-role-badge TeamSwitcher-role-badge--${(
                    team.myRole ?? ''
                  ).toLowerCase()}`}
                >
                  {team.myRole}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

export default TeamSwitcher;
