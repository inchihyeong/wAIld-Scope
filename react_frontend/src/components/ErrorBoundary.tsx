import { Component, ErrorInfo, ReactNode } from 'react';
import './ErrorBoundary.css';

// 앱 전체에 에러 바운더리가 하나도 없었다 — 어디서든 렌더링 중 예외가 하나만 터져도
// React가 트리 전체를 언마운트해 흰 화면만 남는다. 특히 카카오맵처럼 외부 SDK가 DOM을
// 직접 건드리는 화면은 기기·브라우저별로 예외를 던질 여지가 많아 이 문제가 가장 크다
// (탐지 지도 페이지가 "아예 로드가 안 된다"는 증상과 정확히 일치한다).
//
// fallback을 안 넘기면 화면 전체를 흰 페이지로 두지 않는 최소한의 기본 UI를 보여준다.
// "다시 시도"는 상태만 초기화해 자식을 다시 마운트한다 — 페이지 새로고침 없이 재시도.
interface ErrorBoundaryProps {
  children: ReactNode;
  fallback?: (retry: () => void, error: Error) => ReactNode;
}

interface ErrorBoundaryState {
  error: Error | null;
}

class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { error: null };

  static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    // 콘솔에라도 원인을 남겨야 재현 없이도(특히 모바일) 나중에 로그로 추적할 수 있다.
    // eslint-disable-next-line no-console
    console.error('[ErrorBoundary]', error, info.componentStack);
  }

  retry = () => this.setState({ error: null });

  render() {
    const { error } = this.state;
    if (!error) return this.props.children;

    if (this.props.fallback) return this.props.fallback(this.retry, error);

    return (
      <div className="ErrorBoundary-fallback">
        <p>문제가 발생했습니다.</p>
        <button type="button" className="ErrorBoundary-retry" onClick={this.retry}>
          다시 시도
        </button>
      </div>
    );
  }
}

export default ErrorBoundary;
