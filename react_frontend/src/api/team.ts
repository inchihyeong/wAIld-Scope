import { apiFetch } from './client';

// 0.3 — 팀 내 롤은 3단계 고정이고 OWNER는 팀당 정확히 1명이다(DB 유니크 제약).
export type TeamRole = 'OWNER' | 'MANAGER' | 'MEMBER';

export interface TeamSummaryResponse {
  id: number;
  name: string;
  description: string | null;
  myRole: TeamRole;
  memberCount: number;
  robotCount: number;
  joinedAt: string;
}

// 로그인 직후 화면 분기 기준: 소속 팀이 있으면 대시보드로, 없으면 팀 설정으로 보낸다.
// 서버가 joined_at 오름차순으로 주므로 items[0]이 가장 먼저 합류한 팀이다.
export async function getMyTeams(): Promise<TeamSummaryResponse[]> {
  const res = await apiFetch<{ items: TeamSummaryResponse[] }>('/api/v1/teams');

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '팀 목록을 불러오지 못했습니다.');
  }

  return res.data.items;
}

export interface CreateTeamResponse {
  id: number;
  name: string;
  description: string | null;
  myRole: TeamRole;
  memberCount: number;
  robotCount: number;
  createdAt: string;
}

export async function createTeam(
  name: string,
  description: string
): Promise<CreateTeamResponse> {
  const res = await apiFetch<CreateTeamResponse>('/api/v1/teams', {
    method: 'POST',
    body: JSON.stringify(description ? { name, description } : { name }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '팀 생성에 실패했습니다.');
  }

  return res.data;
}

export interface JoinTeamRequestResponse {
  id: number;
  teamId: number;
  teamName: string;
  status: string;
}

// 초대 코드 가입 신청은 즉시 합류가 아니라 PENDING으로 남고 관리자 승인을 거친다.
export async function joinTeamByCode(code: string): Promise<JoinTeamRequestResponse> {
  const res = await apiFetch<JoinTeamRequestResponse>('/api/v1/teams/join', {
    method: 'POST',
    body: JSON.stringify({ code }),
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '참여 신청에 실패했습니다.');
  }

  return res.data;
}

// --- 팀원 관리 (3.4, 3.8, 3.9) ---

export interface TeamMemberResponse {
  userId: number;
  name: string;
  email: string;
  profileImage: string | null;
  role: TeamRole;
  joinedAt: string;
  isMe: boolean;
}

export async function getTeamMembers(teamId: number): Promise<TeamMemberResponse[]> {
  const res = await apiFetch<{ items: TeamMemberResponse[] }>(
    `/api/v1/teams/${teamId}/members`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '팀원 목록을 불러오지 못했습니다.');
  }

  return res.data.items;
}

// role을 OWNER로 바꾸면 소유권 양도다 — 요청자(기존 OWNER)는 자동으로 MANAGER로 강등된다.
export async function changeMemberRole(
  teamId: number,
  userId: number,
  role: TeamRole
): Promise<void> {
  const res = await apiFetch<{ userId: number; role: TeamRole }>(
    `/api/v1/teams/${teamId}/members/${userId}`,
    { method: 'PATCH', body: JSON.stringify({ role }) }
  );

  if (!res.success) {
    throw new Error(res.error?.message ?? '권한 변경에 실패했습니다.');
  }
}

export async function removeMember(teamId: number, userId: number): Promise<void> {
  const res = await apiFetch<null>(`/api/v1/teams/${teamId}/members/${userId}`, {
    method: 'DELETE',
  });

  if (!res.success) {
    throw new Error(res.error?.message ?? '팀원 제거에 실패했습니다.');
  }
}

// 팀 나가기 (3.10). OWNER는 소유권을 먼저 넘겨야 한다 — 서버가 LAST_OWNER(409)로 거부한다.
export async function leaveTeam(teamId: number): Promise<void> {
  const res = await apiFetch<null>(`/api/v1/teams/${teamId}/members/me`, {
    method: 'DELETE',
  });

  if (!res.success) {
    throw new Error(res.error?.message ?? '팀 나가기에 실패했습니다.');
  }
}

// 팀 삭제. OWNER 전용, 소프트 삭제(deleted_at). 로봇이 남아 있으면 409 TEAM_HAS_ROBOTS로
// 거부된다 — 그 메시지는 대수를 담아 그대로 노출해도 되는 문구다.
export async function deleteTeam(teamId: number): Promise<void> {
  const res = await apiFetch<null>(`/api/v1/teams/${teamId}`, {
    method: 'DELETE',
  });

  if (!res.success) {
    throw new Error(res.error?.message ?? '팀 삭제에 실패했습니다.');
  }
}

// --- 초대 코드 (3.11, 3.12) ---

export interface JoinCodeResponse {
  teamId: number;
  joinCode: string | null;
}

export async function getJoinCode(teamId: number): Promise<JoinCodeResponse> {
  const res = await apiFetch<JoinCodeResponse>(`/api/v1/teams/${teamId}/join-code`);

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '초대 코드를 불러오지 못했습니다.');
  }

  return res.data;
}

// 재발급하면 이전 코드는 즉시 무효가 된다 — 유출된 코드를 끊는 수단이기도 하다.
export async function issueJoinCode(teamId: number): Promise<JoinCodeResponse> {
  const res = await apiFetch<JoinCodeResponse>(`/api/v1/teams/${teamId}/join-code`, {
    method: 'POST',
  });

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '초대 코드 발급에 실패했습니다.');
  }

  return res.data;
}

// --- 가입 신청 승인/거절 = 팀원 수락 (3.13, 3.14, 3.15) ---

export interface JoinRequestResponse {
  id: number;
  userId: number;
  userName: string;
  userEmail: string;
  requestedAt: string;
}

export async function getJoinRequests(teamId: number): Promise<JoinRequestResponse[]> {
  const res = await apiFetch<{ items: JoinRequestResponse[] }>(
    `/api/v1/teams/${teamId}/join-requests`
  );

  if (!res.success || !res.data) {
    throw new Error(res.error?.message ?? '가입 신청 목록을 불러오지 못했습니다.');
  }

  return res.data.items;
}

// 승인 시 부여 롤은 MEMBER로 고정된다. 승격은 changeMemberRole로 따로 한다.
export async function approveJoinRequest(teamId: number, requestId: number): Promise<void> {
  const res = await apiFetch<null>(
    `/api/v1/teams/${teamId}/join-requests/${requestId}/approve`,
    { method: 'POST' }
  );

  if (!res.success) {
    throw new Error(res.error?.message ?? '가입 신청 승인에 실패했습니다.');
  }
}

export async function rejectJoinRequest(teamId: number, requestId: number): Promise<void> {
  const res = await apiFetch<null>(
    `/api/v1/teams/${teamId}/join-requests/${requestId}/reject`,
    { method: 'POST' }
  );

  if (!res.success) {
    throw new Error(res.error?.message ?? '가입 신청 거절에 실패했습니다.');
  }
}
