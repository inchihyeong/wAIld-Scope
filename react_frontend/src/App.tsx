import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import Login from './pages/Login';
import Home from './pages/Home';
import TeamManage from './pages/TeamManage';
import RobotManage from './pages/RobotManage';
import Stats from './pages/Stats';
import DetectionMap from './pages/DetectionMap';
import DetectionFeed from './pages/DetectionFeed';
import DailyReport from './pages/DailyReport';
import CreateTeam from './pages/CreateTeam';
import JoinTeam from './pages/JoinTeam';
import Settings from './pages/Settings';
import { SelectedTeamProvider } from './context/SelectedTeamContext';

function App() {
  return (
    <BrowserRouter>
      <SelectedTeamProvider>
        <Routes>
          <Route path="/" element={<Login />} />
          <Route path="/home" element={<Home />} />
          <Route path="/team-manage" element={<TeamManage />} />
          <Route path="/robot-manage" element={<RobotManage />} />
          <Route path="/stats" element={<Stats />} />
          <Route path="/map" element={<DetectionMap />} />
          <Route path="/detections" element={<DetectionFeed />} />
          {/* 개체 관리 페이지 비활성화(2026-08-06) — 기준이 애매해 라우트·내비게이션만
              뺐다. 코드(pages/Individuals.tsx, api/individuals.ts)는 그대로 남겨 뒀다. */}
          <Route path="/reports" element={<DailyReport />} />
          <Route path="/settings" element={<Settings />} />
          <Route path="/team-setup/create" element={<CreateTeam />} />
          <Route path="/team-setup/join" element={<JoinTeam />} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </SelectedTeamProvider>
    </BrowserRouter>
  );
}

export default App;
