const API_BASE_URL = process.env.REACT_APP_API_BASE_URL || 'http://localhost:8080';

const ACCESS_TOKEN_KEY = 'wildscope_access_token';
// /auth/* 는 재발급 재시도 대상이 아니다. 로그인 실패(INVALID_ID_TOKEN 401)나
// 재발급 자체의 실패까지 재시도하면 무한 루프가 된다.
const AUTH_PATH_PREFIX = '/api/v1/auth/';

let accessToken: string | null = sessionStorage.getItem(ACCESS_TOKEN_KEY);

export function setAccessToken(token: string | null) {
  accessToken = token;
  if (token) {
    sessionStorage.setItem(ACCESS_TOKEN_KEY, token);
  } else {
    sessionStorage.removeItem(ACCESS_TOKEN_KEY);
  }
}

export function getAccessToken() {
  return accessToken;
}

export interface ApiErrorBody {
  code: string;
  message: string;
}

export interface ApiResponse<T> {
  success: boolean;
  data: T | null;
  error: ApiErrorBody | null;
}

// 응답 본문이 JSON이 아닐 때(빈 응답, 프록시 에러 페이지 등)도 봉투 모양을 보장해
// 호출부의 `if (!res.success || !res.data)` 관용구가 그대로 동작하게 한다.
function brokenBodyEnvelope(status: number): ApiResponse<never> {
  return {
    success: false,
    data: null,
    error: {
      code: 'INVALID_RESPONSE',
      message: `서버 응답을 해석할 수 없습니다. (HTTP ${status})`,
    },
  };
}

// 재시도 없는 1회 요청. Authorization 헤더를 매번 여기서 새로 만들기 때문에,
// 재발급 이후 재시도하면 바뀐 토큰이 자동으로 실린다.
async function requestOnce<T>(
  path: string,
  options: RequestInit
): Promise<{ status: number; body: ApiResponse<T> }> {
  const headers = new Headers(options.headers);
  headers.set('Content-Type', 'application/json');
  if (accessToken) {
    headers.set('Authorization', `Bearer ${accessToken}`);
  }

  const response = await fetch(`${API_BASE_URL}${path}`, {
    ...options,
    headers,
    credentials: 'include',
  });

  const parsed = (await response.json().catch(() => null)) as ApiResponse<T> | null;

  return {
    status: response.status,
    body: parsed ?? brokenBodyEnvelope(response.status),
  };
}

interface ReissueData {
  accessToken: string;
}

// 동시에 여러 요청이 401을 받아도 재발급은 한 번만 나가야 한다.
// 리프레시 토큰이 rotation 되므로, 두 번째 재발급이 첫 번째가 받은 새 토큰을 무효화해버린다.
let reissuePromise: Promise<boolean> | null = null;

function reissueAccessToken(): Promise<boolean> {
  if (!reissuePromise) {
    reissuePromise = (async () => {
      // requestOnce로 직접 부른다 — apiFetch로 부르면 401 → 재발급 → 401 무한 재귀가 된다.
      const { body } = await requestOnce<ReissueData>('/api/v1/auth/reissue', {
        method: 'POST',
      });

      if (!body.success || !body.data) {
        // 리프레시 쿠키도 만료·무효화된 상태. 토큰을 비우고 원 요청의 401을 그대로 올린다.
        setAccessToken(null);
        return false;
      }

      setAccessToken(body.data.accessToken);
      return true;
    })().finally(() => {
      reissuePromise = null;
    });
  }

  return reissuePromise;
}

// 백엔드 공통 응답 봉투({success, data, error})를 그대로 반환한다.
// httpOnly 리프레시 쿠키를 주고받아야 하므로 credentials: 'include' 필수.
// 0.4 토큰 정책: Access Token이 만료되면 401이 온다. 이때 POST /auth/reissue를 한 번 호출하고
// 원 요청을 재시도한다(정확히 1회).
export async function apiFetch<T>(
  path: string,
  options: RequestInit = {}
): Promise<ApiResponse<T>> {
  const first = await requestOnce<T>(path, options);

  if (first.status !== 401 || path.startsWith(AUTH_PATH_PREFIX)) {
    return first.body;
  }

  const reissued = await reissueAccessToken();
  if (!reissued) {
    return first.body;
  }

  return (await requestOnce<T>(path, options)).body;
}

export interface ApiDownloadResult {
  blob: Blob;
  filename: string | null;
}

// CSV 내보내기(5.10)처럼 JSON이 아니라 파일을 그대로 내려주는 응답 전용 —
// apiFetch는 body를 JSON으로 파싱하므로 못 쓴다. 401 재발급 재시도는 apiFetch와 동일하다.
export async function apiDownload(path: string): Promise<ApiDownloadResult> {
  const doFetch = () => {
    const headers = new Headers();
    if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`);
    return fetch(`${API_BASE_URL}${path}`, { headers, credentials: 'include' });
  };

  let response = await doFetch();

  if (response.status === 401) {
    const reissued = await reissueAccessToken();
    if (reissued) {
      response = await doFetch();
    }
  }

  if (!response.ok) {
    // 성공 응답만 봉투를 벗는다(5.10) — 에러는 여전히 표준 봉투로 온다.
    const body = (await response.json().catch(() => null)) as ApiResponse<never> | null;
    throw new Error(body?.error?.message ?? `파일을 내려받지 못했습니다. (HTTP ${response.status})`);
  }

  const disposition = response.headers.get('Content-Disposition');
  const match = disposition?.match(/filename="?([^"]+)"?/i);

  return { blob: await response.blob(), filename: match ? match[1] : null };
}
