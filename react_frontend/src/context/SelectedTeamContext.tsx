import {
  createContext,
  Dispatch,
  ReactNode,
  SetStateAction,
  useContext,
  useEffect,
  useState,
} from 'react';

const SELECTED_TEAM_KEY = 'wildscope_selected_team_id';

function readStoredTeamId(): number | null {
  const raw = sessionStorage.getItem(SELECTED_TEAM_KEY);
  if (raw === null) return null;
  const parsed = Number(raw);
  return Number.isNaN(parsed) ? null : parsed;
}

interface SelectedTeamContextValue {
  teamId: number | null;
  setTeamId: Dispatch<SetStateAction<number | null>>;
}

const SelectedTeamContext = createContext<SelectedTeamContextValue | null>(null);

// 여러 팀에 속한 사용자가 페이지를 옮겨 다녀도 고른 팀이 풀리지 않도록 앱 전역에서
// 하나만 들고 있는다. sessionStorage에도 반영해 새로고침에도 유지된다 —
// api/client.ts의 accessToken과 같은 방식.
export function SelectedTeamProvider({ children }: { children: ReactNode }) {
  const [teamId, setTeamId] = useState<number | null>(readStoredTeamId);

  useEffect(() => {
    if (teamId === null) {
      sessionStorage.removeItem(SELECTED_TEAM_KEY);
    } else {
      sessionStorage.setItem(SELECTED_TEAM_KEY, String(teamId));
    }
  }, [teamId]);

  return (
    <SelectedTeamContext.Provider value={{ teamId, setTeamId }}>
      {children}
    </SelectedTeamContext.Provider>
  );
}

export function useSelectedTeam(): SelectedTeamContextValue {
  const ctx = useContext(SelectedTeamContext);
  if (!ctx) {
    throw new Error('useSelectedTeam은 SelectedTeamProvider 내부에서만 사용할 수 있습니다.');
  }
  return ctx;
}
