import React from 'react';
import ReactDOM from 'react-dom/client';
import './index.css';
import App from './App';
import ErrorBoundary from './components/ErrorBoundary';
import reportWebVitals from './reportWebVitals';

const root = ReactDOM.createRoot(
  document.getElementById('root') as HTMLElement
);
root.render(
  <React.StrictMode>
    {/* 최상위 안전망 — 어느 화면이든 렌더링 중 예외가 하나만 나도 앱 전체가 흰 화면으로
        꺼지는 걸 막는다. 화면별로 더 좁은 범위의 바운더리(예: DetectionMap의 카카오맵)를
        따로 둘 수도 있지만, 거기서 못 잡은 것도 최소한 여기서는 걸러 재시도 버튼을 준다. */}
    <ErrorBoundary>
      <App />
    </ErrorBoundary>
  </React.StrictMode>
);

// If you want to start measuring performance in your app, pass a function
// to log results (for example: reportWebVitals(console.log))
// or send to an analytics endpoint. Learn more: https://bit.ly/CRA-vitals
reportWebVitals();
