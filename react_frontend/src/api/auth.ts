import { apiFetch, setAccessToken } from './client';

export interface UserResponse {
  id: number;
  email: string;
  name: string;
  profileImage: string | null;
  role: string;
  status: string;
  createdAt: string;
}

interface LoginResponse {
  accessToken: string;
  user: UserResponse;
}

// 구글 ID Token(GIS credential)을 서버로 보내 로그인/자동 가입한다.
export async function loginWithGoogle(idToken: string): Promise<UserResponse> {
  const res = await apiFetch<LoginResponse>('/api/v1/auth/google', {
    method: 'POST',
    body: JSON.stringify({ idToken }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '로그인에 실패했습니다.');
  }

  setAccessToken(res.data.accessToken);
  return res.data.user;
}

// 이메일/비밀번호 로그인 — DB에 비밀번호가 심어진 계정(시연용 테스트 계정 등) 전용.
// 회원가입 API는 없다. 응답 모양이 구글 로그인과 동일해서 성공 처리(토큰 저장)를 그대로 재사용한다.
// 이메일 없음/비밀번호 오류/구글 전용 계정 3가지 모두 401 + 동일 메시지로 오므로
// 여기서도 구분하지 않고 error.message를 그대로 올린다.
export async function loginWithPassword(email: string, password: string): Promise<UserResponse> {
  const res = await apiFetch<LoginResponse>('/api/v1/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '로그인에 실패했습니다.');
  }

  setAccessToken(res.data.accessToken);
  return res.data.user;
}

export async function logout(): Promise<void> {
  await apiFetch('/api/v1/auth/logout', { method: 'POST' });
  setAccessToken(null);
}

// 1.4 — 시스템 설정의 계정 패널용. 로그인 응답에도 user가 오지만 저장해두지 않으므로,
// 로그인 이후 시점에 "지금 로그인된 내 정보"가 필요하면 이걸로 다시 받는다.
export async function getMe(): Promise<UserResponse> {
  const res = await apiFetch<UserResponse>('/api/v1/users/me');

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '내 정보를 불러오지 못했습니다.');
  }

  return res.data;
}
