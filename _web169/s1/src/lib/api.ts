// 백엔드(Spring Boot) 연동 경계. 화면은 이 파일만 알고, DTO→뷰 모델 변환도 여기서 합니다.
// 서버가 준비되기 전에는 NEXT_PUBLIC_API_BASE_URL 을 비워두면 목업으로 동작합니다.
// 값이 있으면 next.config.mjs 가 /api · /oauth2 를 그 서버로 넘깁니다(프록시).
// 그래서 요청은 항상 같은 주소(/api/...)로 보내고, 로그인 쿠키도 같은 주소에 저장됩니다.
import { API_ERROR_EN, FIELD_ERROR_EN, isEnglishPage } from "@/i18n/api-errors";
import { ApplyAnswer, GameCharacter, GameTitle, JobPosting, JobPostingDetail, OrgProfile, PlayerProfile, PlayerSummary, PostingLevel, UserRole } from "./types";
import { mockOrgList } from "./mock-org-list";
import { PostingFilters, toQueryString } from "./postings";
import { AccountSettings, AlertChannel, mockSettings } from "./settings";
import { ApplicationItem, mockApplications } from "./applications";
import { AdminDashboard, AdminLevel, AdminMe, mockAdminDashboard, mockAdminMe } from "./admin";
import { mockVerifications, VerifyRequest } from "./admin-verify";
import { mockReports, ReportCase, ReportKind, SuspendDays } from "./admin-reports";
import { Member, MemberProfile, MemberProfileEdit, MemberRole, mockMembers, SuspendLen } from "./admin-members";
import { mockPlayer } from "./mock-player";
import { mockCharacters } from "./characters";
import { mockOrgProfile } from "./mock-org-profile";
import { AdminPosting, mockAdminPostings } from "./admin-postings";
import { AdminApplication, AdminApplicationDetail, AdminApplicationFilter, mockAdminApplicationDetail, mockAdminApplications } from "./admin-applications";
import { AdminNotificationLog, AdminNotificationLogFilter, MOCK_APPLICATION_LOGS, filterMockNotificationLogs, mockAdminNotificationLogs } from "./admin-notification-logs";
import { AdminBanner, BannerMap, BannerSlotId, mockBanners } from "./admin-banners";
import { Banner, BannerSlot, DEFAULT_BANNERS, PublicBanner, toBanner } from "./home";
import { AdminNotice, mockNotices, mockReach, NoticeAudience, Reach } from "./admin-notices";
import { AdminAccount, mockAdminAccounts } from "./admin-admins";
import { AUDIT_KINDS, AuditEntry, AuditKind, AuditRange, inRange, mockAudit } from "./admin-audit";
import { mockVisitFlow, VisitFlow, VisitFlowQuery } from "./admin-visits";
import { mockServerStatus, ServerStatus } from "./admin-server-status";
import { isNewNotice, mockPublicNotices, Notice } from "./notices";
import { shrinkForUpload, UPLOAD_LIMIT_BYTES } from "./shrink-image";
import { AdminTip, AdminTournament, AdminTournamentTab, mockAdminTips, mockAdminTournaments, tabOf } from "./admin-tournaments";
import { mockMyTips, mockMyTournaments, mockTournamentDetails, mockTournamentList, MyTip, MyTournament, TipForm, TipStatus, TournamentCard, TournamentDetail, TournamentFilter, TournamentForm } from "./tournaments";
import { BoardForm, BoardGameData, BoardPost, BoardPosition, BoardViewer, mockBoardPosts, mockBoardViewers, mockValBoardPosts, mockValBoardViewers, OW_BOARD, publicBoards, ServerBoardGameData, ServerBoardPost, ServerBoardViewer, toBoardGame, toBoardPost, toBoardViewer, VAL_BOARD, withOtherBoards } from "./clan-board";
import { ClanWarData, mockClanWar, ServerClanWarData, toClanWar } from "./clan-war";
import { ListClan, mockClanList } from "./clan-list";
import { InboxItem, mockInbox } from "./inbox";
import { AppNotification, mockNotifications } from "./notifications";
import { mockMyRecruits, mockRecruitClan, mockRecruitDetail, mockRecruitList, MyRecruitRow, RecruitClanBrief, RecruitDetail, RecruitFormValues, RecruitListItem } from "./clan-recruit";
import { ClanDiscordStatus, ClanProfile, ClanRole, ClanServer, ClanSettings, DiscordServerCheck, MOCK_DISCORD, ManageJoinRequest, mockClanProfile, mockManageRequests } from "./clans";
import { ClanApplication, mockClanApplications } from "./admin-clans";
import { ClanWarDispute, DisputeOutcome, mockDisputes } from "./admin-disputes";
import {
  ClanHandedOver,
  HandedOver,
  ManagedClan,
  ManagedClanForm,
  ManagedExtra,
  ManagedOrg,
  ManagedPlayer,
  ManagedPlayerExtra,
  ManagedPosting,
  ManagedRecruit,
  ManagedRecruitExtra,
  mockManagedClanProfile,
  mockManagedClans,
  mockManagedOrgs,
  mockManagedPlayers,
  mockManagedPosting,
  mockManagedRecruit,
  PlayerHandedOver,
} from "./admin-managed";

/** 서버 주소 — 목업인지 판단 + 서버 화면에서 직접 부를 때. 브라우저 요청에는 안 붙여요(프록시가 넘겨줌) */
export const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL ?? "";
export const USE_MOCK = API_BASE === "";

/** 브라우저가 화면째 이동하는 주소(구글 · 디스코드 로그인, 디스코드 연결 · 봇 초대)는 프록시를 거치지 않고 서버 주소로 바로 보냅니다.
 *  서버가 심는 중간 상태 쿠키가 api 주소에 붙어야, 디스코드 · 구글에서 api 주소로 돌아왔을 때 읽힙니다.
 *  목업 모드(API_BASE 비움)에서는 지금처럼 같은 주소 */
export function apiNavUrl(path: string) {
  return `${API_BASE}${path}`;
}

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
    public code?: string,
    /** 필드별 유효성 오류 — 폼에 그대로 뿌릴 수 있는 형태 */
    public fields?: Record<string, string>
  ) {
    // 영어 화면이면 code 로 영어 문구를 골라요 (L-3a #139, src/i18n/api-errors.ts). 모르는 code 는 서버 문구 그대로
    const en = isEnglishPage();
    super(en && code && API_ERROR_EN[code] ? API_ERROR_EN[code] : message);
    if (en && fields) this.fields = Object.fromEntries(Object.keys(fields).map((k) => [k, FIELD_ERROR_EN]));
  }
}

type Init = RequestInit & { token?: string | null };

/** 서버 화면(Server Component)에서 부를 때: 브라우저가 보낸 로그인 쿠키를 서버로 그대로 넘깁니다.
 *  next/headers 는 서버에서만 되므로 여기서만 불러옵니다. 요청 밖(빌드 등)이면 쿠키 없이 */
async function serverSessionCookie(): Promise<string | undefined> {
  try {
    const { cookies } = await import("next/headers");
    const value = (await cookies()).get("lftall_session")?.value;
    return value ? `lftall_session=${value}` : undefined;
  } catch {
    return undefined;
  }
}

async function request<T>(path: string, init: Init = {}): Promise<T> {
  const { token, headers, ...rest } = init;
  // 브라우저: 같은 주소(/api/...) → next.config.mjs 프록시가 서버로 넘김
  // 서버 화면: 프록시를 거치지 않으니 서버 주소를 직접 붙이고, 쿠키도 직접 넘김
  const onServer = typeof window === "undefined";
  const cookie = onServer ? await serverSessionCookie() : undefined;
  const res = await fetch(onServer ? `${API_BASE}${path}` : path, {
    ...rest,
    headers: {
      "Content-Type": "application/json",
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(cookie ? { Cookie: cookie } : {}),
      ...headers,
    },
    cache: "no-store",
  });

  if (!res.ok) {
    // 서버 에러 바디 규약: { code, message, fields? }
    const body = await res.json().catch(() => ({}) as Record<string, unknown>);
    throw new ApiError(
      res.status,
      (body.message as string) ?? `요청에 실패했습니다 (${res.status})`,
      body.code as string | undefined,
      body.fields as Record<string, string> | undefined
    );
  }
  if (res.status === 204) return undefined as T;
  return (await res.json()) as T;
}

/* ─────────── 인증 ─────────── */

export interface AuthTokens {
  accessToken: string;
  refreshToken?: string;
  role: UserRole;
  /** 헤더 내 메뉴에 쓰는 표시 정보 — 로그인·가입 응답에 함께 내려주세요 */
  user?: {
    displayName: string;
    email: string;
    /** 가입·로그인 방식 — 새 프로필 연락 채널을 미리 채울 때 씁니다 */
    provider?: "google" | "discord" | "email";
    /** 디스코드로 가입했거나 연결했으면 아이디 (예: haewol#2041) */
    discord?: string;
    /** 선수 프로필 사진 · 구단 로고 주소 — 헤더 동그라미에 씀 (8-6). 없으면 글자 */
    avatarUrl?: string;
  };
}

export interface SignupBody {
  email: string;
  password: string;
  role: Exclude<UserRole, "ADMIN">;
  /** PLAYER */
  nickname?: string;
  mainGameTitle?: string;
  /** ORG */
  orgName?: string;
  gameTitles?: string[];
  /** HOST — 주최 이름 (필수 · 50자, lftall-api #142) */
  hostName?: string;
  agreedToTerms: boolean;
  /** 메일로 받은 6자리 — auth.signupCode 로 먼저 받음 (lftall-api #104) */
  emailCode?: string;
  /** 가입할 때 화면 언어 — 알림 · DM · 이메일 언어로 저장 (lftall-api #161) */
  locale?: "ko" | "en";
}

/** GET /api/auth/oauth/signup — 소셜 첫 가입 고르는 화면 미리 채우기 (lftall-api #154). role = 가입 화면에서 미리 고른 값 */
export interface OAuthSignupInfo {
  provider: "GOOGLE" | "DISCORD";
  email: string;
  name?: string;
  role?: "PLAYER" | "ORG" | "HOST";
}

/** POST /api/auth/oauth/signup — SignupBody 에서 이메일 · 비밀번호 · 코드를 뺀 칸. 이름을 비우면 소셜 이름 */
export interface OAuthSignupBody {
  role: "PLAYER" | "ORG" | "HOST";
  nickname?: string;
  mainGameTitle?: string;
  orgName?: string;
  gameTitles?: string[];
  hostName?: string;
  agreedToTerms: boolean;
  /** 가입할 때 화면 언어 (lftall-api #161) */
  locale?: "ko" | "en";
}

/** GET /api/auth/me — 쿠키 세션으로 지금 로그인한 사람 (토큰은 안 내려옴) */
export interface AuthMe {
  role: UserRole;
  user: NonNullable<AuthTokens["user"]>;
}

export const auth = {
  /** 인증 안 된 예전 이메일 회원은 403 EMAIL_VERIFY_REQUIRED + 코드 메일 → emailCode 와 같이 다시 (lftall-api #104) */
  login: (email: string, password: string, emailCode?: string) =>
    request<AuthTokens>("/api/auth/login", {
      method: "POST",
      body: JSON.stringify(emailCode ? { email, password, emailCode } : { email, password }),
    }),
  /** 가입 인증 코드 메일 → 204 (10분 · 1회용). 409 EMAIL_TAKEN · 429 EMAIL_CODE_TOO_SOON (1분에 한 번) · EMAIL_CODE_LIMIT (하루 10번).
   *  locale = 메일 언어 (지금 화면 언어, lftall-api #161) */
  signupCode: async (email: string, locale?: "ko" | "en"): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>("/api/auth/signup/code", { method: "POST", body: JSON.stringify({ email, locale }) });
  },
  signup: (body: SignupBody) =>
    request<AuthTokens>("/api/auth/signup", { method: "POST", body: JSON.stringify(body) }),
  refresh: (refreshToken: string) =>
    request<AuthTokens>("/api/auth/refresh", {
      method: "POST",
      body: JSON.stringify({ refreshToken }),
    }),
  /** 세션 삭제 + 쿠키 지우기. 로그인 안 했어도 204 */
  logout: () => request<void>("/api/auth/logout", { method: "POST" }),
  /** 로그인 안 했으면 401 */
  me: () => request<AuthMe>("/api/auth/me"),
  /** 비밀번호 찾기 — 가입 여부와 상관없이 204 (lftall-api #69). 가입된 이메일이면 /reset?token= 링크 메일 (30분 · 1회용) */
  forgotPassword: async (email: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>("/api/auth/password/forgot", { method: "POST", body: JSON.stringify({ email }) });
  },
  /** 메일 링크의 token 으로 새 비밀번호 → 204, 모든 기기 로그아웃. 400 RESET_LINK_INVALID (틀림 · 만료 · 이미 씀) · VALIDATION_FAILED */
  resetPassword: async (token: string, password: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>("/api/auth/password/reset", { method: "POST", body: JSON.stringify({ token, password }) });
  },
  /** 소셜 로그인 · 가입 시작 — 이미 가입했으면 서버가 로그인 쿠키를 심고 돌려보내고, 처음이면 /signup/social 로 보냅니다 (lftall-api #154).
   *  role = 고르는 화면의 처음 선택값 (가입 화면에서 고른 역할, 이미 가입한 회원은 서버가 무시) */
  oauthUrl: (provider: "google" | "discord", role?: "PLAYER" | "ORG" | "HOST") =>
    apiNavUrl(`/oauth2/authorization/${provider}`) + (role ? `?role=${role}` : ""),
  /** 소셜 첫 가입 대기 (쿠키) → 404 OAUTH_SIGNUP_EXPIRED 면 30분이 지났거나 없음 */
  oauthSignupInfo: async (): Promise<OAuthSignupInfo> => {
    if (USE_MOCK) return { provider: "GOOGLE", email: "new@gmail.com", name: "새 회원" };
    return request<OAuthSignupInfo>("/api/auth/oauth/signup");
  },
  /** 소셜 첫 가입 마치기 → 201 AuthTokens (로그인 쿠키). 400 TERMS_REQUIRED · 404 OAUTH_SIGNUP_EXPIRED · 409 EMAIL_TAKEN · NICKNAME_TAKEN */
  oauthSignup: async (body: OAuthSignupBody): Promise<AuthTokens> => {
    if (USE_MOCK) return { accessToken: "mock", role: body.role, user: { displayName: "새 회원", email: "new@gmail.com", provider: "google" } };
    return request<AuthTokens>("/api/auth/oauth/signup", { method: "POST", body: JSON.stringify(body) });
  },
};

/* ─────────── 관리자 로그인 · 초대 수락 ─────────── */

/** 비밀번호가 맞으면 받는 1회용 확인 (5분). setup 이면 인증 앱을 처음 등록 → otpauthUrl 을 앱에 넣고 코드 입력 */
export interface AdminChallenge {
  challenge: string;
  setup: boolean;
  otpauthUrl?: string;
}

/** 초대 메일 링크를 열었을 때 — expiresAt 은 ISO UTC */
export interface AdminInviteInfo {
  name: string;
  email: string;
  level: AdminLevel;
  expiresAt: string;
}

const MOCK_OTPAUTH = "otpauth://totp/LFTALL:junho%40lftall.gg?secret=JBSWY3DPEHPK3PXP&issuer=LFTALL&digits=6&period=30";

/** 관리자는 일반 로그인(/api/auth/login)이 안 되고 여기로만 들어옵니다 (lftall-api #37, #51) */
export const adminAuth = {
  /** POST /api/auth/admin/login — 틀리면 401 INVALID_CREDENTIALS (일반 로그인과 같은 문구) */
  login: async (email: string, password: string): Promise<AdminChallenge> => {
    if (USE_MOCK) return { challenge: "mock", setup: email.startsWith("new"), otpauthUrl: email.startsWith("new") ? MOCK_OTPAUTH : undefined };
    return request<AdminChallenge>("/api/auth/admin/login", { method: "POST", body: JSON.stringify({ email, password }) });
  },
  /** POST /api/auth/admin/verify — 맞으면 로그인 쿠키(12시간). 401 INVALID_CODE · TOO_MANY_ATTEMPTS · CHALLENGE_EXPIRED */
  verify: async (challenge: string, code: string): Promise<AuthTokens> => {
    if (USE_MOCK) return { accessToken: "mock-admin", role: "ADMIN", user: { displayName: "준호", email: "junho@lftall.gg", provider: "email" } };
    return request<AuthTokens>("/api/auth/admin/verify", { method: "POST", body: JSON.stringify({ challenge, code }) });
  },
  /** GET /api/auth/admin/invite?token= — 404 INVITE_NOT_FOUND · 410 INVITE_EXPIRED */
  invite: async (token: string): Promise<AdminInviteInfo> => {
    if (USE_MOCK) return { name: "도윤", email: "doyun@lftall.gg", level: "OPERATOR", expiresAt: new Date(Date.now() + 48 * 3600 * 1000).toISOString() };
    return request<AdminInviteInfo>(`/api/auth/admin/invite?token=${encodeURIComponent(token)}`);
  },
  /** POST /api/auth/admin/invite/accept → 204. 2단계 인증은 다음 관리자 로그인에서 등록. 409 EMAIL_IN_USE */
  acceptInvite: async (token: string, password: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>("/api/auth/admin/invite/accept", { method: "POST", body: JSON.stringify({ token, password }) });
  },
};

/* ─────────── 공고 ─────────── */

// 서버가 페이지네이션을 붙일 것을 전제한 래퍼. 목업 경로도 같은 형태로 맞춥니다.
export interface Page<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
}

/** 서버 DTO — 필드명이 확정되면 이 타입만 고치고 toJobPosting 으로 흡수합니다. */
export interface PostingDto {
  postingId: string;
  org: { orgId: string; name: string; logoUrl?: string; verified: boolean; managed?: boolean };
  title: string;
  gameTitle: string;
  position: string;
  /** 모집 포지션 전부 (lftall-api #121) — position 은 그 첫 번째 */
  positions?: string[];
  requiredTier?: string;
  employmentType: string;
  /** 고용 형태 "기타" 의 직접 입력 내용 (lftall-api #132) */
  employmentDetail?: string;
  level: PostingLevel;
  region: string;
  description: string;
  status: "OPEN" | "CLOSED";
  deadline?: string;
  createdAt: string;
}

export function toJobPosting(dto: PostingDto): JobPosting {
  return dto as unknown as JobPosting;
}

export const postings = {
  /** 목록 — 필터는 화면과 동일한 쿼리스트링 규약(toQueryString)을 그대로 씁니다. */
  list: async (filters: PostingFilters, page = 0, size = 20): Promise<Page<JobPosting>> => {
    const qs = toQueryString(filters);
    const sep = qs ? "&" : "?";
    const res = await request<Page<PostingDto>>(`/api/postings${qs}${sep}page=${page}&size=${size}`);
    return { ...res, content: res.content.map(toJobPosting) };
  },
  get: (id: string) => request<JobPostingDetail>(`/api/postings/${id}`),
  create: (body: Omit<PostingDto, "postingId" | "org" | "createdAt" | "status">, token: string) =>
    request<PostingDto>("/api/postings", { method: "POST", body: JSON.stringify(body), token }),
  close: (id: string, token: string) =>
    request<void>(`/api/postings/${id}/close`, { method: "PATCH", token }),
};

/* ─────────── 선수 ─────────── */

export const players = {
  /** 선수 찾기 목록 — 필수 항목을 채우고 영입 제안을 켠 사람, 최근 수정순 최대 500줄.
   *  선수 · 스태프를 둘 다 고른 사람은 kind 별로 한 줄씩. 필터 · 탭 건수는 화면에서 (lftall-api #59) */
  /** sort = "popular" 이면 인기순 (#129), 없으면 최신순 */
  list: (sort?: string | null) => request<PlayerSummary[]>(sort ? `/api/players?sort=${sort}` : "/api/players"),
  /** id 자리에 "me" = 내 프로필 (로그인 필요, 없으면 401) */
  get: (id: string) => request<PlayerProfile>(`/api/players/${id}`),
  /** 본인 프로필 수정 (PLAYER 토큰) */
  update: (id: string, body: Partial<PlayerProfile>, token: string) =>
    request<PlayerProfile>(`/api/players/${id}`, { method: "PATCH", body: JSON.stringify(body), token }),
  /** 영입 제안 받기 on/off */
  setOpenToOffers: (id: string, openToOffers: boolean, token: string) =>
    request<void>(`/api/players/${id}/offers`, {
      method: "PATCH",
      body: JSON.stringify({ openToOffers }),
      token,
    }),
  /** 이 선수 조건에 맞는 공고 */
  matches: (id: string) => request<JobPosting[]>(`/api/players/${id}/matches`),
};

/* ─────────── 구단 (내 공고) ─────────── */

export interface OrgSummary {
  orgId: string;
  name: string;
  region: string;
  gameTitles: string[];
  verified: boolean;
  /** 없으면 대표 게임 로고로 대체 */
  logoUrl?: string;
  /** 인증 상태 — 낸 적 없음 · 심사 중 · 인증 · 반려 (lftall-api #72) */
  verification: OrgVerification;
}

export type OrgVerification = "NONE" | "PENDING" | "VERIFIED" | "REJECTED";

/** 구단 목록 한 줄 — GET /api/orgs. region · gameTitles 는 표시값("한국" · "오버워치 2") */
export interface OrgListItem {
  orgId: string;
  name: string;
  region: string;
  gameTitles: string[];
  verified: boolean;
  /** 없으면 대표 게임 로고로 대체 */
  logoUrl?: string;
  level: PostingLevel;
  /** 지금 모집 중인 공고 수 */
  openPostings: number;
  /** 운영자가 대신 만든 미가입 구단 (lftall-api #110) — 아니면 빠짐 */
  managed?: boolean;
}

/** 구단 목록 필터 — game · level 은 "all" 이면 거르지 않음, q 는 구단 이름 검색 */
export interface OrgListFilters {
  game: "all" | GameTitle;
  level: "all" | PostingLevel;
  q: string;
}

export const orgs = {
  /** 구단 목록 — 누구나 · 인증 안 된 구단 포함, 모집 중 공고 많은 순 (size 최대 50) */
  list: async (f: OrgListFilters, page = 0, size = 20): Promise<Page<OrgListItem>> => {
    if (USE_MOCK) {
      const q = f.q.trim().toLowerCase();
      const all = mockOrgList
        .filter((o) => f.game === "all" || o.gameTitles.includes(f.game))
        .filter((o) => f.level === "all" || o.level === f.level)
        .filter((o) => !q || o.name.toLowerCase().includes(q))
        .sort((a, b) => b.openPostings - a.openPostings);
      return { content: all.slice(page * size, (page + 1) * size), page, size, totalElements: all.length };
    }
    const qs = new URLSearchParams({ page: String(page), size: String(size) });
    if (f.game !== "all") qs.set("game", f.game);
    if (f.level !== "all") qs.set("level", f.level);
    if (f.q.trim()) qs.set("q", f.q.trim());
    return request<Page<OrgListItem>>(`/api/orgs?${qs}`);
  },
  /** 로그인한 구단 정보 — 가입 직후(구단 등록 전)에는 region 이 "". 프로필 전체는 get(orgId) 로 */
  me: (token?: string | null) => request<OrgSummary>("/api/orgs/me", { token }),
  /** 구단 공개 프로필 — {id} 는 진짜 id ("me" 는 서버가 OrgSummary 를 줌 → me() 로 id 를 먼저 받기). 비로그인이면 discord · email 이 빠지고, 숨긴 구단은 본인 말고 404 */
  get: (id: string, token?: string | null) => request<OrgProfile>(`/api/orgs/${id}`, { token }),
  /** 구단 공개 프로필의 공고 — 누구나 · 마감 포함 · 최근 등록순 (조회수 없음, 숨긴 공고는 본인만) */
  postings: (id: string, token?: string | null) => request<JobPosting[]>(`/api/orgs/${id}/postings`, { token }),
  /** 내가 올린 공고 전체 (마감 포함) */
  myPostings: (token: string) => request<JobPosting[]>("/api/orgs/me/postings", { token }),
  /** 마감 처리 / 다시 모집 */
  setClosed: (postingId: string, closed: boolean, token: string) =>
    request<void>(`/api/postings/${postingId}/${closed ? "close" : "reopen"}`, {
      method: "PATCH",
      token,
    }),
};

/* ─────────── 설정 · 알림 · 디스코드 연결 ─────────── */

/** GET /api/me/settings */
export async function getMySettings(token: string | null, role: Exclude<UserRole, "ADMIN">): Promise<AccountSettings> {
  if (USE_MOCK) return mockSettings(role);
  return request<AccountSettings>("/api/me/settings", { token });
}

/** PATCH /api/me/settings/alerts  { alertId, channel, on } — 스위치 하나 바뀔 때마다 바로 저장합니다 */
export async function updateAlert(token: string | null, alertId: string, channel: AlertChannel, on: boolean) {
  if (USE_MOCK) return;
  await request<void>("/api/me/settings/alerts", { method: "PATCH", token, body: JSON.stringify({ alertId, channel, on }) });
}

/** PATCH /api/me/settings/locale { locale } → 204 — 알림 · 디스코드 DM · 이메일 언어 (lftall-api #161).
 *  로그인한 채로 언어 버튼을 누르거나 설정의 「알림 언어」를 바꿀 때 */
export async function updateMyLocale(token: string | null, locale: "ko" | "en") {
  if (USE_MOCK) return;
  await request<void>("/api/me/settings/locale", { method: "PATCH", token, body: JSON.stringify({ locale }) });
}

/** 디스코드 OAuth 시작 주소 — 서버가 state 를 만들고 디스코드로 보낸 뒤 {back}?discord=connected 로 돌려보냅니다 */
export function discordConnectUrl(back = "/me/settings") {
  return apiNavUrl(`/api/me/discord/connect?redirect=${encodeURIComponent(back)}`);
}

/** DELETE /api/me/discord — 연결 해제. 서버는 DM 알림을 모두 끄고 공개 프로필의 디스코드 연락처를 숨깁니다 */
export async function disconnectDiscord(token: string | null) {
  if (USE_MOCK) return;
  await request<void>("/api/me/discord", { method: "DELETE", token });
}

/** DELETE /api/me — 회원 탈퇴 */
export async function deleteAccount(token: string | null) {
  if (USE_MOCK) return;
  await request<void>("/api/me", { method: "DELETE", token });
}

/* ─────────── 지원 ─────────── */

/** 지원할 때 보내는 답 하나 — SHORT · LONG · CHOICE · DATE 는 value, MULTI · FILE 은 values */
export type ApplyAnswerInput = { questionId: string; value?: string; values?: string[] };

/** POST /api/postings/{id}/applications { message, answers?, consent?, position? }
 *  서버가 지원 시점의 프로필 스냅샷을 붙이고, 구단 담당자에게 디스코드 DM(봇)·이메일을 보냅니다.
 *  지원서 질문이 있는 공고는 answers 와 consent: true(구단에 답변 제공 동의)가 필요해요 (lftall-api #102)
 *  포지션이 2개 이상인 공고는 position(지원 포지션)이 필요해요 — 없거나 목록에 없으면 400 INVALID_POSITION (lftall-api #121)
 *  에러 code: ALREADY_APPLIED · POSTING_CLOSED · PROFILE_INCOMPLETE · NOT_PLAYER
 *  · CONSENT_REQUIRED · ANSWER_REQUIRED · PHONE_NOT_ALLOWED · INVALID_UPLOAD · QUESTIONS_CHANGED(409, 새로고침) */
export async function applyToPosting(
  token: string | null,
  postingId: string,
  message: string,
  answers?: ApplyAnswerInput[],
  consent?: boolean,
  position?: string,
): Promise<{ applicationId: string; appliedAt: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 700));
    return { applicationId: `app-${postingId}-mock`, appliedAt: new Date().toISOString().slice(0, 10) };
  }
  return request("/api/postings/" + postingId + "/applications", {
    method: "POST",
    token,
    body: JSON.stringify({ message, ...(answers ? { answers, consent } : {}), ...(position ? { position } : {}) }),
  });
}

/** GET /api/postings/{id}/applications/me — 내가 이 공고에 지원했는지 (없으면 404 → null) */
export async function getMyApplication(token: string | null, postingId: string): Promise<MyApplication | null> {
  if (USE_MOCK) return null;
  try {
    return await request<MyApplication>("/api/postings/" + postingId + "/applications/me", { token });
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/** DELETE /api/postings/{id}/applications/me — 지원 취소. 구단 지원자 목록에서 빠집니다(보낸 DM 은 그대로). */
export async function cancelMyApplication(token: string | null, postingId: string) {
  if (USE_MOCK) return;
  await request<void>("/api/postings/" + postingId + "/applications/me", { method: "DELETE", token });
}

/** 내 지원 — answers 는 내가 낸 지원서 답 (질문 없는 공고였거나 지웠으면 없어요).
 *  appliedPosition 은 지원 포지션 (lftall-api #121, 그 전 지원은 없어요) */
export type MyApplication = { applicationId: string; appliedAt: string; message: string; answers?: ApplyAnswer[]; appliedPosition?: string };

/** GET /api/org/postings/{id}/applications — 공고 소유 구단만. 지원 취소한 선수는 빠져 있습니다. */
export async function getPostingApplications(token: string | null, postingId: string): Promise<ApplicationItem[]> {
  if (USE_MOCK) return mockApplications[postingId] ?? [];
  return request<ApplicationItem[]>("/api/org/postings/" + postingId + "/applications", { token });
}

/* ─────────── 관리자 ─────────── */

/** GET /api/admin/me — 관리자 등급(SUPER · OPERATOR). 관리자가 아니면 서버가 404 */
export async function getAdminMe(token: string | null): Promise<AdminMe> {
  if (USE_MOCK) return mockAdminMe;
  return request<AdminMe>("/api/admin/me", { token });
}

/** PATCH /api/admin/me { name } (1~20자) → 204. 처리 기록의 예전 이름은 그대로 남아요 */
export async function renameAdmin(token: string | null, name: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>("/api/admin/me", { method: "PATCH", token, body: JSON.stringify({ name }) });
}

/** 관리자 사이드바 배지 — 대기 중인 건수 */
export interface AdminCounts {
  verify: number;
  clans: number;
  disputes: number;
  reports: number;
  /** 대회 승인 대기 + 수정됨 (lftall-api #146) */
  tournaments: number;
}

/** GET /api/admin/counts (BACKEND.md 6장, API.md 에는 없음) */
export async function getAdminCounts(token: string | null): Promise<AdminCounts> {
  if (USE_MOCK) return { verify: 4, clans: 3, disputes: 2, reports: 7, tournaments: 3 };
  return request<AdminCounts>("/api/admin/counts", { token });
}

/** GET /api/admin/dashboard — 대기 건수 · 지표 · 일별 추이(30일) · 대기열 상위 · 최근 처리 기록 */
export async function getAdminDashboard(token: string | null): Promise<AdminDashboard> {
  if (USE_MOCK) return mockAdminDashboard;
  return request<AdminDashboard>("/api/admin/dashboard", { token });
}

/** GET /api/admin/verifications — 대기·반려·승인 전체 (서버에서 status 로 나눠 받아도 됩니다) */
export async function getVerifications(token: string | null): Promise<VerifyRequest[]> {
  if (USE_MOCK) return mockVerifications;
  return request<VerifyRequest[]>("/api/admin/verifications", { token });
}

/** POST /api/admin/verifications/{id}/approve — 구단에 인증 배지 부여 + 알림 + 처리 기록 */
export async function approveVerification(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/verifications/${id}/approve`, { method: "POST", token, body: JSON.stringify({ memo }) });
}

/** POST /api/admin/verifications/{id}/reject — 사유·안내문은 구단에 그대로 전달, allowResubmit 이면 재제출 허용 */
export async function rejectVerification(
  token: string | null,
  id: string,
  body: { reasons: string[]; message: string; allowResubmit: boolean }
): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/verifications/${id}/reject`, { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 신고 ─────────── */

const MOCK_REPORTED = "lftall-mock-reported";
const mockReported = (): string[] => {
  try {
    return JSON.parse(window.localStorage.getItem(MOCK_REPORTED) ?? "[]");
  } catch {
    return [];
  }
};

/** GET /api/reports/mine?kind=&targetId= → { reported } — 내가 이 대상을 이미 신고했는지 */
export async function getMyReportStatus(token: string | null, kind: ReportKind, targetId: string): Promise<boolean> {
  if (USE_MOCK) return mockReported().includes(`${kind}:${targetId}`);
  const qs = new URLSearchParams({ kind, targetId }).toString();
  return (await request<{ reported: boolean }>(`/api/reports/mine?${qs}`, { token })).reported;
}

/** POST /api/reports — 사용자 신고. 같은 대상 중복 신고는 서버가 409 */
export async function submitReport(
  token: string | null,
  body: { kind: ReportKind; targetId: string; reason: string; text: string }
): Promise<void> {
  if (USE_MOCK) {
    const key = `${body.kind}:${body.targetId}`;
    const list = mockReported();
    if (list.includes(key)) throw new ApiError(409, "이미 신고한 대상입니다", "ALREADY_REPORTED");
    window.localStorage.setItem(MOCK_REPORTED, JSON.stringify([...list, key]));
    return;
  }
  await request<void>("/api/reports", { method: "POST", token, body: JSON.stringify(body) });
}

/** GET /api/admin/reports — 대상별로 묶인 신고 (미처리 · 처리 완료) */
export async function getReports(token: string | null): Promise<ReportCase[]> {
  if (USE_MOCK) return mockReports;
  return request<ReportCase[]>("/api/admin/reports", { token });
}

/** POST /api/admin/reports/{id}/resolve — 숨김 · 경고 · 정지. 영구 정지는 서버도 SUPER 만 허용 */
export async function resolveReport(
  token: string | null,
  id: string,
  body: { action: "HIDE" | "WARN" | "SUSPEND"; suspendDays?: SuspendDays; ownerMessage: string; memo: string }
): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/reports/${id}/resolve`, { method: "POST", token, body: JSON.stringify(body) });
}

/** POST /api/admin/reports/{id}/dismiss — 기각. 신고자에게 결과 안내 */
export async function dismissReport(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/reports/${id}/dismiss`, { method: "POST", token, body: JSON.stringify({ memo }) });
}

/* ─────────── 회원 관리 ─────────── */

/** GET /api/admin/members?q=&role= — 최근 가입순 최대 MEMBER_LIMIT 명. q = 이름 · 이메일 일부.
 *  상태(?status=)는 보내지 않고 화면에서 나눠요 (상태 칩마다 건수를 보여 주려고). 목업은 전체를 주고 화면에서 거릅니다 */
export async function getMembers(token: string | null, f: { q?: string; role?: MemberRole } = {}): Promise<Member[]> {
  if (USE_MOCK) return mockMembers;
  const qs = new URLSearchParams();
  if (f.q) qs.set("q", f.q);
  if (f.role) qs.set("role", f.role);
  const tail = qs.toString();
  return request<Member[]>(`/api/admin/members${tail ? `?${tail}` : ""}`, { token });
}

/** POST /api/admin/members/{id}/suspend — 영구(PERM)는 서버도 SUPER 만 허용 */
export async function suspendMember(
  token: string | null,
  id: string,
  body: { days: SuspendLen; reason: string; message: string; memo: string }
): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/members/${id}/suspend`, { method: "POST", token, body: JSON.stringify(body) });
}

/** POST /api/admin/members/{id}/warn — 누적 3회면 서버가 자동 7일 정지 */
export async function warnMember(token: string | null, id: string, body: { reason: string; message: string; memo: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/members/${id}/warn`, { method: "POST", token, body: JSON.stringify(body) });
}

/** POST /api/admin/members/{id}/unsuspend */
export async function unsuspendMember(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/members/${id}/unsuspend`, { method: "POST", token, body: JSON.stringify({ memo }) });
}

/** POST /api/admin/members/{id}/role { role, reason } → 204 (lftall-api #144). 그 역할로 쌓인 활동이 있으면 409 ROLE_HAS_ACTIVITY (message 에 무엇이 있는지), 같은 역할 400 SAME_ROLE.
 *  바뀌면 그 회원 세션이 모두 끊겨서 다시 로그인해야 해요 */
export async function changeMemberRole(token: string | null, id: string, body: { role: MemberRole; reason: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/members/${id}/role`, { method: "POST", token, body: JSON.stringify(body) });
}

/** GET /api/admin/members/{id}/profile — 관리자 프로필 수정 화면 초기값 (lftall-api #100). 목업은 회원 역할에 맞는 목업 프로필 */
export async function getMemberProfile(token: string | null, id: string): Promise<MemberProfile> {
  if (USE_MOCK) {
    const m = mockMembers.find((x) => x.memberId === id);
    if (!m) throw new ApiError(404, "찾을 수 없습니다", "NOT_FOUND");
    return m.role === "ORG" ? { kind: "ORG", org: { ...mockOrgProfile, name: m.name } } : { kind: "PLAYER", player: { ...mockPlayer, nickname: m.name } };
  }
  return request<MemberProfile>(`/api/admin/members/${id}/profile`, { token });
}

/** PATCH /api/admin/members/{id}/profile { reason, player? | org? } — 사진 · 로고는 지우기만 (새 파일이면 400 ADMIN_IMAGE_DELETE_ONLY) */
export async function saveMemberProfile(token: string | null, id: string, body: MemberProfileEdit): Promise<MemberProfile> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 400));
    return getMemberProfile(token, id);
  }
  return request<MemberProfile>(`/api/admin/members/${id}/profile`, { method: "PATCH", token, body: JSON.stringify(body) });
}

/** POST /api/admin/members/{id}/withdraw — SUPER 만. 탈퇴 대기 → 30일 뒤 개인정보 삭제 */
export async function withdrawMember(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/members/${id}/withdraw`, { method: "POST", token, body: JSON.stringify({ memo }) });
}

/* ─────────── 지원 내역 (lftall-api #175) ─────────── */

/** GET /api/admin/applications?q=&status= (lftall-api #177) — 전체 지원, 최근 지원순 200건, 취소 포함.
 *  q = 닉네임 · 공고 제목 · 구단 이름 일부, status = REVIEW · HOLD · PASS · FAIL · CANCELED(취소한 것만) */
export async function getAdminApplications(
  token: string | null,
  f: { q?: string; status?: AdminApplicationFilter } = {},
): Promise<AdminApplication[]> {
  if (USE_MOCK) {
    const q = f.q?.trim().toLowerCase();
    return mockAdminApplications.filter(
      (a) =>
        (!q || [a.nickname, a.postingTitle, a.orgName].some((v) => v.toLowerCase().includes(q))) &&
        (!f.status || (f.status === "CANCELED" ? !!a.canceledAt : !a.canceledAt && a.status === f.status)),
    );
  }
  const p = new URLSearchParams();
  if (f.q?.trim()) p.set("q", f.q.trim());
  if (f.status) p.set("status", f.status);
  const tail = p.toString();
  return request<AdminApplication[]>(`/api/admin/applications${tail ? `?${tail}` : ""}`, { token });
}

/** GET /api/admin/members/{id}/applications — 그 회원이 낸 지원 (취소 포함, 최근 지원순 최대 500건). 목록은 처리 기록에 안 남아요 */
export async function getAdminMemberApplications(token: string | null, memberId: string): Promise<AdminApplication[]> {
  if (USE_MOCK) return mockAdminApplications.filter((a) => a.memberId === memberId);
  return request<AdminApplication[]>(`/api/admin/members/${memberId}/applications`, { token });
}

/** GET /api/admin/postings/{id}/applications — 그 공고 지원자 (취소 포함, 최근 지원순 최대 500건) */
export async function getAdminPostingApplications(token: string | null, postingId: string): Promise<AdminApplication[]> {
  if (USE_MOCK) return mockAdminApplications.filter((a) => a.postingId === postingId);
  return request<AdminApplication[]>(`/api/admin/postings/${postingId}/applications`, { token });
}

/** GET /api/admin/applications/{id} — 지원서 답 · 구단 메모. 열 때마다 처리 기록 「지원서 열람」 */
export async function getAdminApplication(token: string | null, applicationId: string): Promise<AdminApplicationDetail> {
  if (USE_MOCK) {
    const d = mockAdminApplicationDetail(applicationId);
    if (!d) throw new ApiError(404, "지원서를 찾을 수 없어요", "NOT_FOUND");
    return d;
  }
  return request<AdminApplicationDetail>(`/api/admin/applications/${applicationId}`, { token });
}

/* ─────────── 알림 발송 기록 (lftall-api #179) ─────────── */

/** GET /api/admin/notification-logs?q=&kind=&channel=&result= — 최근 90일, 최근 알림순 200건. 열람은 처리 기록에 안 남아요 */
export async function getAdminNotificationLogs(token: string | null, f: AdminNotificationLogFilter = {}): Promise<AdminNotificationLog[]> {
  if (USE_MOCK) return filterMockNotificationLogs(f);
  const p = new URLSearchParams();
  if (f.q?.trim()) p.set("q", f.q.trim());
  if (f.kind) p.set("kind", f.kind);
  if (f.channel) p.set("channel", f.channel);
  if (f.result) p.set("result", f.result);
  const tail = p.toString();
  return request<AdminNotificationLog[]>(`/api/admin/notification-logs${tail ? `?${tail}` : ""}`, { token });
}

/** GET /api/admin/members/{id}/notification-logs — 그 회원이 받은 알림 (최근 200건) */
export async function getAdminMemberNotificationLogs(token: string | null, memberId: string): Promise<AdminNotificationLog[]> {
  if (USE_MOCK) return mockAdminNotificationLogs.filter((l) => l.member.memberId === memberId);
  return request<AdminNotificationLog[]>(`/api/admin/members/${memberId}/notification-logs`, { token });
}

/** GET /api/admin/applications/{id}/notification-logs — 그 지원으로 구단에 간 「새 지원자」 알림 (대신 올린 공고 등은 []) */
export async function getAdminApplicationNotificationLogs(token: string | null, applicationId: string): Promise<AdminNotificationLog[]> {
  if (USE_MOCK) {
    const ids = MOCK_APPLICATION_LOGS[applicationId] ?? [];
    return mockAdminNotificationLogs.filter((l) => ids.includes(l.notificationId));
  }
  return request<AdminNotificationLog[]>(`/api/admin/applications/${applicationId}/notification-logs`, { token });
}

/* ─────────── 공고 관리 ─────────── */

/** GET /api/admin/postings?q=&level= — 숨김·마감 포함, 최근 등록순 최대 POSTING_LIMIT 건 + 미처리 신고 공고. openReports 는 미처리 신고 수.
 *  상태(?status=)는 보내지 않고 화면에서 나눠요 (칩마다 건수). 목업은 전체를 주고 화면에서 거릅니다 */
export async function getAdminPostings(token: string | null, f: { q?: string; level?: "PRO" | "AMATEUR" } = {}): Promise<AdminPosting[]> {
  if (USE_MOCK) return mockAdminPostings;
  const qs = new URLSearchParams();
  if (f.q) qs.set("q", f.q);
  if (f.level) qs.set("level", f.level);
  const tail = qs.toString();
  return request<AdminPosting[]>(`/api/admin/postings${tail ? `?${tail}` : ""}`, { token });
}

/** POST /api/admin/postings/{id}/hide — resolveReports 면 연결된 미처리 신고도 HIDE 로 함께 종료 */
export async function hideAdminPosting(
  token: string | null,
  id: string,
  body: { reason: string; message: string; memo: string; resolveReports: boolean }
): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/postings/${id}/hide`, { method: "POST", token, body: JSON.stringify(body) });
}

/** POST /api/admin/postings/{id}/unhide — 숨기기 전 상태로 복귀 */
export async function unhideAdminPosting(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/postings/${id}/unhide`, { method: "POST", token, body: JSON.stringify({ memo }) });
}

/** POST /api/admin/postings/{id}/close — 강제 마감 */
export async function closeAdminPosting(token: string | null, id: string, body: { message: string; memo: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/postings/${id}/close`, { method: "POST", token, body: JSON.stringify(body) });
}

/** DELETE /api/admin/postings/{id} — SUPER 만. 지원 내역까지 삭제, 처리 기록에는 제목·사유만 */
export async function deleteAdminPosting(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/postings/${id}`, { method: "DELETE", token, body: JSON.stringify({ memo }) });
}

/* ─────────── 대신 올리기 (lftall-api #110) ─────────── */

/** GET /api/admin/managed-orgs — 대신 만든 구단 전부 (최근 만든 순) + 각 구단 공고 (숨김 · 마감 포함) */
export async function getManagedOrgs(token: string | null): Promise<ManagedOrg[]> {
  if (USE_MOCK) return mockManagedOrgs;
  return request<ManagedOrg[]>("/api/admin/managed-orgs", { token });
}

/** 만들기 POST /api/admin/managed-orgs → { orgId } · 수정 PATCH /api/admin/managed-orgs/{id}
 *  구단 폼 값 그대로 — 연락처(discord · email)는 서버가 무시하고 공개 links 만, 인증 신청 없음 */
export async function saveManagedOrg<T extends object>(token: string | null, values: T, orgId?: string): Promise<{ orgId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { orgId: orgId ?? `mo${Date.now()}` };
  }
  if (orgId) {
    const o = await request<OrgProfile>(`/api/admin/managed-orgs/${orgId}`, { method: "PATCH", token, body: JSON.stringify(values) });
    return { orgId: o.orgId };
  }
  return request<{ orgId: string }>("/api/admin/managed-orgs", { method: "POST", token, body: JSON.stringify(values) });
}

/** GET /api/admin/managed-postings/{id} — 수정 화면 초기값 (공고 상세 + 허락 메모). 일반 구단 공고면 404 */
export async function getManagedPosting(token: string | null, id: string): Promise<ManagedPosting> {
  if (USE_MOCK) {
    const p = mockManagedPosting(id);
    if (!p) throw new ApiError(404, "찾을 수 없습니다", "NOT_FOUND");
    return p;
  }
  return request<ManagedPosting>(`/api/admin/managed-postings/${id}`, { token });
}

/** 올리기 POST /api/admin/managed-orgs/{orgId}/postings · 수정 PATCH /api/admin/managed-postings/{postingId}
 *  본문 { posting: 공고 폼 값 (연락처 없어도 됨), externalApplyUrl, sourceUrl, permissionNote } → { postingId } */
export async function saveManagedPosting<T extends object>(
  token: string | null,
  posting: T,
  extra: ManagedExtra,
  target: { orgId: string } | { postingId: string }
): Promise<{ postingId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { postingId: "postingId" in target ? target.postingId : `mp${Date.now()}` };
  }
  const body = JSON.stringify({
    posting,
    externalApplyUrl: extra.externalApplyUrl.trim(),
    sourceUrl: extra.sourceUrl.trim() || null,
    permissionNote: extra.permissionNote.trim(),
  });
  return "postingId" in target
    ? request<{ postingId: string }>(`/api/admin/managed-postings/${target.postingId}`, { method: "PATCH", token, body })
    : request<{ postingId: string }>(`/api/admin/managed-orgs/${target.orgId}/postings`, { method: "POST", token, body });
}

/** POST /api/admin/managed-orgs/{id}/handover { email, memo } — 그 구단 계정으로 공고를 옮기고 대신 만든 구단은 지워요.
 *  에러: 404 ACCOUNT_NOT_FOUND · 409 NOT_ORG_ACCOUNT · ACCOUNT_NOT_ACTIVE · ORG_NOT_REGISTERED (문구는 HANDOVER_ERRORS) */
export async function handoverManagedOrg(token: string | null, id: string, body: { email: string; memo: string }): Promise<HandedOver> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 400));
    const m = mockManagedOrgs.find((x) => x.org.orgId === id);
    return { orgId: "o1", moved: m?.postings.length ?? 0 };
  }
  return request<HandedOver>(`/api/admin/managed-orgs/${id}/handover`, { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 대신 올리기 · 클랜 (lftall-api #112) ─────────── */

/** GET /api/admin/managed-clans — 대신 만든 클랜 전부 (최근 만든 순) + 각 클랜 모집 글 (임시저장 · 마감 · 숨김 포함) */
export async function getManagedClans(token: string | null): Promise<ManagedClan[]> {
  if (USE_MOCK) return structuredClone(mockManagedClans);
  return request<ManagedClan[]>("/api/admin/managed-clans", { token });
}

/** 만들기 POST /api/admin/managed-clans → { clanId } · 수정 PATCH /api/admin/managed-clans/{id}
 *  에러: 400 INVALID_CLAN_TAG · 409 CLAN_TAG_TAKEN · 400 VALIDATION_FAILED (가입 링크 등) */
export async function saveManagedClan(token: string | null, values: ManagedClanForm, clanId?: string): Promise<{ clanId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { clanId: clanId ?? `mc${Date.now()}` };
  }
  if (clanId) {
    const c = await request<ClanProfile>(`/api/admin/managed-clans/${clanId}`, { method: "PATCH", token, body: JSON.stringify(values) });
    return { clanId: c.clanId };
  }
  return request<{ clanId: string }>("/api/admin/managed-clans", { method: "POST", token, body: JSON.stringify(values) });
}

/** GET /api/admin/managed-recruits/{id} — 수정 화면 초기값 (모집 글 상세 + 허락 메모). 일반 클랜 글이면 404 */
export async function getManagedRecruit(token: string | null, id: string): Promise<ManagedRecruit> {
  if (USE_MOCK) {
    const r = mockManagedRecruit(id);
    if (!r) throw new ApiError(404, "찾을 수 없습니다", "NOT_FOUND");
    return r;
  }
  return request<ManagedRecruit>(`/api/admin/managed-recruits/${id}`, { token });
}

/** 올리기 POST /api/admin/managed-clans/{clanId}/recruits · 수정 PATCH /api/admin/managed-recruits/{recruitId}
 *  본문 { recruit: 모집 글 폼 값 (status DRAFT · OPEN, closesAt null = 상시), sourceUrl, permissionNote } → { recruitId }
 *  에러: 409 RECRUIT_ALREADY_OPEN (게시 중 글은 클랜당 1개) · 409 RECRUIT_CLOSED */
export async function saveManagedRecruit(
  token: string | null,
  recruit: RecruitFormValues & { status: "DRAFT" | "OPEN"; closesAt: string | null },
  extra: ManagedRecruitExtra,
  target: { clanId: string } | { recruitId: string }
): Promise<{ recruitId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { recruitId: "recruitId" in target ? target.recruitId : `mr${Date.now()}` };
  }
  const body = JSON.stringify({ recruit, sourceUrl: extra.sourceUrl.trim() || null, permissionNote: extra.permissionNote.trim() });
  return "recruitId" in target
    ? request<{ recruitId: string }>(`/api/admin/managed-recruits/${target.recruitId}`, { method: "PATCH", token, body })
    : request<{ recruitId: string }>(`/api/admin/managed-clans/${target.clanId}/recruits`, { method: "POST", token, body });
}

/** POST /api/admin/managed-recruits/{id}/close — 게시 중 글만 (409 RECRUIT_NOT_OPEN) */
export async function closeManagedRecruit(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/managed-recruits/${id}/close`, { method: "POST", token });
}

/** DELETE /api/admin/managed-recruits/{id} — 목록에서 내려가요 (되돌릴 수 없음) */
export async function deleteManagedRecruit(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/managed-recruits/${id}`, { method: "DELETE", token });
}

/** POST /api/admin/managed-clans/{id}/handover { clanTag, memo } — 가입 · 승인된 클랜으로 모집 글을 옮기고 대신 만든 클랜은 지워요.
 *  에러: 404 CLAN_NOT_FOUND · 409 CLAN_NOT_APPROVED (문구는 CLAN_HANDOVER_ERRORS) */
export async function handoverManagedClan(token: string | null, id: string, body: { clanTag: string; memo: string }): Promise<ClanHandedOver> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 400));
    const m = mockManagedClans.find((x) => x.clan.clanId === id);
    return { clanId: "c1", moved: m?.recruits.length ?? 0, closed: 0 };
  }
  return request<ClanHandedOver>(`/api/admin/managed-clans/${id}/handover`, { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 대신 올리기 · 선수 (lftall-api #126) ─────────── */

/** GET /api/admin/managed-players — 대신 등록한 선수 전부 (최근 만든 순, 숨김 포함) */
export async function getManagedPlayers(token: string | null): Promise<ManagedPlayer[]> {
  if (USE_MOCK) return structuredClone(mockManagedPlayers);
  return request<ManagedPlayer[]>("/api/admin/managed-players", { token });
}

/** GET /api/admin/managed-players/{id} — 수정 화면 초기값. 회원 프로필이면 404 */
export async function getManagedPlayer(token: string | null, id: string): Promise<ManagedPlayer> {
  if (USE_MOCK) {
    const m = mockManagedPlayers.find((x) => x.player.playerId === id);
    if (!m) throw new ApiError(404, "찾을 수 없습니다", "NOT_FOUND");
    return structuredClone(m);
  }
  return request<ManagedPlayer>(`/api/admin/managed-players/${id}`, { token });
}

/** 만들기 POST /api/admin/managed-players · 수정 PATCH /api/admin/managed-players/{id}
 *  본문 = 내 프로필 저장과 같은 키 + contact · permissionNote (+ 만들 때 ageConfirmed). 사진은 이 관리자가 올린 파일만
 *  에러: 400 UNDER_14 · 409 NICKNAME_TAKEN · 400 VALIDATION_FAILED (문구는 MANAGED_PLAYER_ERRORS) */
export async function saveManagedPlayer(
  token: string | null,
  profile: Record<string, unknown>,
  extra: ManagedPlayerExtra,
  playerId?: string
): Promise<ManagedPlayer> {
  const body = {
    ...profile,
    contact: extra.contact.trim() || null,
    permissionNote: extra.permissionNote.trim(),
    ...(playerId ? {} : { ageConfirmed: extra.ageConfirmed }),
  };
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    const base = mockManagedPlayers[0].player;
    return {
      player: { ...base, ...(body as Partial<PlayerProfile>), playerId: playerId ?? `pl-m${Date.now()}`, contact: extra.contact.trim() || undefined },
      permissionNote: extra.permissionNote.trim(),
      createdAt: new Date().toISOString(),
    };
  }
  return playerId
    ? request<ManagedPlayer>(`/api/admin/managed-players/${playerId}`, { method: "PATCH", token, body: JSON.stringify(body) })
    : request<ManagedPlayer>("/api/admin/managed-players", { method: "POST", token, body: JSON.stringify(body) });
}

/** DELETE /api/admin/managed-players/{id} — 완전 삭제 (되돌릴 수 없음, 본인이 요청했을 때) */
export async function deleteManagedPlayer(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/managed-players/${id}`, { method: "DELETE", token });
}

/** POST /api/admin/managed-players/{id}/handover { email, memo, overwrite? } — 그 선수 계정에 이 프로필을 붙여요 (가입 때 생긴 빈 프로필은 지움).
 *  overwrite = 선수가 이미 저장한 프로필을 지우고 덮어쓰기 (lftall-api #138, 되돌릴 수 없음)
 *  에러: 404 ACCOUNT_NOT_FOUND · 409 NOT_PLAYER_ACCOUNT · ACCOUNT_NOT_ACTIVE · PROFILE_ALREADY_SAVED · PROFILE_HIDDEN · NICKNAME_TAKEN (문구는 PLAYER_HANDOVER_ERRORS) */
export async function handoverManagedPlayer(
  token: string | null,
  id: string,
  body: { email: string; memo: string; overwrite?: boolean },
): Promise<PlayerHandedOver> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 400));
    return { playerId: id };
  }
  return request<PlayerHandedOver>(`/api/admin/managed-players/${id}/handover`, { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 배너 관리 ─────────── */

/** GET /api/banners?slot= — 지금 노출 중인 배너 (노출 순서, 로그인 없이). 목업이거나 서버에 하나도 없으면 · 못 받으면 기본 배너 (lib/home.ts) */
export async function getBanners(slot: BannerSlot): Promise<Banner[]> {
  const fallback = DEFAULT_BANNERS[slot];
  if (USE_MOCK) return fallback;
  try {
    const items = await request<PublicBanner[]>(`/api/banners?slot=${slot}`);
    return items.length ? items.map(toBanner) : fallback;
  } catch {
    return fallback;
  }
}

/** GET /api/admin/banners — 슬롯별 전체 (꺼짐·예약·종료 포함), 배열 순서 = 노출 순서 */
export async function getAdminBanners(token: string | null): Promise<BannerMap> {
  if (USE_MOCK) return structuredClone(mockBanners);
  return request<BannerMap>("/api/admin/banners", { token });
}

/** PUT /api/admin/banners/{slot} — 순서 포함 슬롯 전체 저장 (추가·수정·삭제·순서 변경 모두 이 한 번) */
export async function saveBannerSlot(token: string | null, slot: BannerSlotId, items: AdminBanner[]): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/banners/${slot}`, { method: "PUT", token, body: JSON.stringify({ items }) });
}

/** POST /api/admin/uploads (multipart, 용도 BANNER 고정) → { url } (공개 주소) — 목업은 브라우저 미리보기 URL */
export async function uploadBannerImage(token: string | null, file: File): Promise<string> {
  if (USE_MOCK) return URL.createObjectURL(file);
  const body = new FormData();
  body.append("file", file);
  const res = await fetch("/api/admin/uploads", {
    method: "POST",
    body,
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
  });
  if (!res.ok) {
    // 서버 에러 바디 { code, message } — FILE_TOO_LARGE · UNSUPPORTED_FILE_TYPE · INVALID_FILE …
    const err = await res.json().catch(() => ({}) as Record<string, unknown>);
    throw new ApiError(res.status, (err.message as string) ?? "업로드에 실패했습니다", (err.code as string) ?? "UPLOAD_FAILED");
  }
  return ((await res.json()) as { url: string }).url;
}

/* ─────────── 서비스 공지 ─────────── */

/** GET /api/admin/notices — 게시 중 · 예약 · 임시저장 · 종료 전체 */
export async function getAdminNotices(token: string | null): Promise<AdminNotice[]> {
  if (USE_MOCK) return structuredClone(mockNotices);
  return request<AdminNotice[]>("/api/admin/notices", { token });
}

/** GET /api/admin/notices/reach?audience= — 받는 사람 수 { mail, dm, ad } */
export async function getNoticeReach(token: string | null, audience: NoticeAudience): Promise<Reach> {
  if (USE_MOCK) return mockReach[audience];
  return request<Reach>(`/api/admin/notices/reach?audience=${audience}`, { token });
}

/** PUT /api/admin/notices/{id} (새 공지는 POST /api/admin/notices) — 임시저장 */
export async function saveNoticeDraft(token: string | null, n: AdminNotice): Promise<{ noticeId: string }> {
  if (USE_MOCK) return { noticeId: n.noticeId.startsWith("new-") ? `n${Date.now()}` : n.noticeId };
  const isNew = n.noticeId.startsWith("new-");
  return request<{ noticeId: string }>(isNew ? "/api/admin/notices" : `/api/admin/notices/${n.noticeId}`, {
    method: isNew ? "POST" : "PUT",
    token,
    body: JSON.stringify({ ...n, status: "DRAFT" }),
  });
}

/** POST /api/admin/notices/{id}/publish — start 가 미래면 예약. sendNow 면 알림을 큐에 넣고(예약이면 시작 시각에) 다시 보낼 수 없게 잠급니다 */
export async function publishNotice(token: string | null, n: AdminNotice, sendNow: boolean): Promise<{ noticeId: string }> {
  if (USE_MOCK) return { noticeId: n.noticeId.startsWith("new-") ? `n${Date.now()}` : n.noticeId };
  return request<{ noticeId: string }>(`/api/admin/notices/${n.noticeId}/publish`, { method: "POST", token, body: JSON.stringify({ ...n, sendNow }) });
}

/** POST /api/admin/notices/{id}/end — 게시 내리기 (상단 띠도 해제) */
export async function endNotice(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/notices/${id}/end`, { method: "POST", token });
}

/** DELETE /api/admin/notices/{id} — 임시저장 · 종료만 */
export async function deleteNotice(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/notices/${id}`, { method: "DELETE", token });
}

/* ─────────── 관리자 계정 (SUPER 만) ─────────── */

/** GET /api/admin/admins */
export async function getAdminAccounts(token: string | null): Promise<AdminAccount[]> {
  if (USE_MOCK) return structuredClone(mockAdminAccounts);
  return request<AdminAccount[]>("/api/admin/admins", { token });
}

/** POST /api/admin/admins/invite — 72시간 유효 링크 메일 발송 */
export async function inviteAdmin(token: string | null, body: { name: string; email: string; level: AdminLevel }): Promise<{ adminId: string }> {
  if (USE_MOCK) return { adminId: `ad-${Date.now()}` };
  return request<{ adminId: string }>("/api/admin/admins/invite", { method: "POST", token, body: JSON.stringify(body) });
}

/** POST /api/admin/admins/{id}/invite/resend */
export async function resendAdminInvite(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/admins/${id}/invite/resend`, { method: "POST", token });
}

/** DELETE /api/admin/admins/{id}/invite */
export async function cancelAdminInvite(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/admins/${id}/invite`, { method: "DELETE", token });
}

/** PATCH /api/admin/admins/{id} { level } — 서버도 본인 변경 · 마지막 SUPER 강등을 막습니다 */
export async function changeAdminLevel(token: string | null, id: string, level: AdminLevel): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/admins/${id}`, { method: "PATCH", token, body: JSON.stringify({ level }) });
}

/** POST /api/admin/admins/{id}/enable | disable — 비활성화하면 세션 즉시 폐기 */
export async function setAdminActive(token: string | null, id: string, active: boolean): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/admins/${id}/${active ? "enable" : "disable"}`, { method: "POST", token });
}

/** POST /api/admin/admins/{id}/reset-2fa */
export async function resetAdminTwoFactor(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/admins/${id}/reset-2fa`, { method: "POST", token });
}

/* ─────────── 처리 기록 (SUPER 만) ─────────── */

/** 처리 기록 거르기 — actor 는 기록에 남은 이름 그대로 ("운영자 민지") */
export interface AuditFilters {
  range?: AuditRange;
  kind?: AuditKind;
  actor?: string;
  q?: string;
}

/** GET /api/admin/audit?range=&kind=&actor=&q= — 서버가 걸러서 최신순 최대 1000건 (AUDIT_LIMIT).
 *  목업은 같은 규칙으로 화면 쪽에서 거릅니다 */
export async function getAuditLog(token: string | null, f: AuditFilters = {}): Promise<AuditEntry[]> {
  if (USE_MOCK) {
    const kindFn = (AUDIT_KINDS.find((k) => k[0] === (f.kind ?? "ALL")) ?? AUDIT_KINDS[0])[2];
    const q = f.q?.trim().toLowerCase();
    return mockAudit.filter(
      (e) =>
        inRange(e, f.range ?? "ALL") &&
        kindFn(e) &&
        (!f.actor || f.actor === "ALL" || e.actor === f.actor) &&
        (!q || `${e.target} ${e.note}`.toLowerCase().includes(q))
    );
  }
  const qs = new URLSearchParams(Object.entries(f).filter(([, v]) => v) as [string, string][]).toString();
  return request<AuditEntry[]>(`/api/admin/audit${qs ? `?${qs}` : ""}`, { token });
}

/** GET /api/admin/audit/export?range=&kind=&actor=&q= → CSV 파일 (서버가 만듦: BOM · 한국 시간 · IP 가림 · 파일 이름).
 *  서버는 내보낸 사실도 기록에 남깁니다. 로그인은 쿠키로 (같은 주소라 fetch 가 자동으로 보냄) */
export async function exportAuditCsv(
  token: string | null,
  filters: { range: AuditRange; kind: AuditKind; actor: string; q: string },
  rows: AuditEntry[]
): Promise<void> {
  let blob: Blob;
  let fileName = `lftall-audit-${new Date().toISOString().slice(0, 10)}.csv`;
  if (USE_MOCK) {
    const esc = (v: string) => `"${v.replaceAll('"', '""')}"`;
    const head = ["시각", "관리자", "처리", "대상", "메모", "접속 IP"];
    const body = rows.map((r) => [new Date(r.at).toLocaleString("ko-KR"), r.actor, r.action, r.target, r.note, r.ip].map(esc).join(","));
    blob = new Blob(["\uFEFF" + [head.join(","), ...body].join("\n")], { type: "text/csv;charset=utf-8" });
  } else {
    const qs = new URLSearchParams({ ...filters }).toString();
    const res = await fetch(`/api/admin/audit/export?${qs}`, {
      credentials: "same-origin",
      headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    });
    if (!res.ok) throw new ApiError(res.status, "내보내기에 실패했습니다", "EXPORT_FAILED");
    blob = await res.blob();
    // Content-Disposition: attachment; filename="lftall-audit-2026-10-13.csv"
    fileName = /filename="?([^";]+)"?/.exec(res.headers.get("Content-Disposition") ?? "")?.[1] ?? fileName;
  }
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = fileName;
  link.click();
  URL.revokeObjectURL(url);
}

/* ─────────── 공지 (사용자) ─────────── */

/** GET /api/notices — 게시 중인 공지만 (예약·임시저장·종료 제외). 서버 컴포넌트에서 호출 */
export async function getPublicNotices(): Promise<Notice[]> {
  if (USE_MOCK) return mockPublicNotices;
  return request<Notice[]>("/api/notices");
}

/** GET /api/notices/unread — 이 계정이 공지사항을 마지막으로 연 뒤 올라온 새 글(3일 이내) 수 (lftall-api #124) */
export async function getNoticeUnread(token: string | null): Promise<number> {
  if (USE_MOCK) return mockPublicNotices.filter((n) => isNewNotice(n)).length;
  return (await request<{ count: number }>("/api/notices/unread", { token })).count;
}

/** POST /api/notices/seen — 공지사항을 열었음 → 204. 다른 기기에서도 새 글이 빠짐 */
export async function seeNotices(token: string | null): Promise<void> {
  if (USE_MOCK) return;
  await request<void>("/api/notices/seen", { method: "POST", token });
}

/** GET /api/notices/{id} — 없거나 내려간 공지면 null */
export async function getPublicNotice(id: string): Promise<Notice | null> {
  if (USE_MOCK) return mockPublicNotices.find((n) => n.noticeId === id) ?? null;
  try {
    return await request<Notice>(`/api/notices/${id}`);
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/** GET /api/notices/pinned — 상단 띠 공지 (하나, 없으면 null) */
export async function getPinnedNotice(): Promise<Notice | null> {
  if (USE_MOCK) return mockPublicNotices.find((n) => n.pinned) ?? null;
  try {
    return await request<Notice>("/api/notices/pinned");
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/* ─────────── 클랜 ─────────── */

/** GET /api/clans/discord/verify — 봇 초대(OAuth) 콜백 후 서버 정보·조건 확인.
 *  목업에서는 결과 키(pass | fewMembers | notAdmin)로 고릅니다. */
export async function verifyClanDiscord(token: string | null, mock: keyof typeof MOCK_DISCORD = "pass"): Promise<DiscordServerCheck> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 1200));
    return MOCK_DISCORD[mock];
  }
  return request<DiscordServerCheck>("/api/clans/discord/verify", { token });
}

/** POST /api/clans — 심사 대기(PENDING)로 생성. 서버도 태그 형식·중복과 디스코드 조건을 다시 확인합니다 */
export async function createClan(
  token: string | null,
  /** divisions: 게임 팀 1개 이상 — 팀장은 만든 사람(클랜장). logoUrl = uploadFile(…, "CLAN_LOGO") 로 먼저 올린 주소 (선택) */
  body: { name: string; tag: string; divisions: { game: string; server: ClanServer }[]; intro: string; discordServerId: string; logoUrl?: string }
): Promise<{ clanId: string }> {
  if (USE_MOCK) return { clanId: `c-${Date.now()}` };
  return request<{ clanId: string }>("/api/clans", { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 관리자 · 클랜 심사 ─────────── */

/** GET /api/admin/clans — 디스코드 자동 확인을 통과한 신청 (대기 · 반려 · 승인) */
export async function getAdminClanApplications(token: string | null): Promise<ClanApplication[]> {
  if (USE_MOCK) return structuredClone(mockClanApplications);
  return request<ClanApplication[]>("/api/admin/clans", { token });
}

/** POST /api/admin/clans/{id}/approve — 인증 클랜 · 레이팅 1,000 · 2부로 시작, 클랜장에게 이메일·DM */
export async function approveClan(token: string | null, id: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/clans/${id}/approve`, { method: "POST", token, body: JSON.stringify({ memo }) });
}

/** POST /api/admin/clans/{id}/reject — allowResubmit=false 면 같은 디스코드 서버로 재신청 불가 */
export async function rejectClan(
  token: string | null,
  id: string,
  body: { reasons: string[]; message: string; allowResubmit: boolean }
): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/clans/${id}/reject`, { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 클랜 프로필 · 가입 신청 ─────────── */

/** GET /api/clans/{id} — 보는 사람에 따라 discordInvite · requests · myRequestPending 이 달라집니다 */
export async function getClanProfile(token: string | null, id: string): Promise<ClanProfile | null> {
  if (USE_MOCK) return mockClanFromList(id);
  try {
    return await request<ClanProfile>(`/api/clans/${id}`, { token });
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/** POST /api/clans/{id}/join-requests — 게임당 클랜 1개 · 대기 신청 1개 (서버가 409 로 막습니다) */
/** POST /api/clans/{id}/join-requests { game, position, tier, message } — 게임마다 클랜 1곳, 팀마다 대기 신청 1개 */
export async function sendClanJoinRequest(token: string | null, id: string, body: { game: string; position: string; tier: string; message: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/join-requests`, { method: "POST", token, body: JSON.stringify(body) });
}

/** DELETE /api/clans/{id}/join-requests/me */
export async function cancelClanJoinRequest(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/join-requests/me`, { method: "DELETE", token });
}

/** POST /api/clans/{id}/join-requests/{requestId}/approve | decline — 클랜장·운영진. 승인하면 디스코드 초대 DM */
export async function decideClanJoinRequest(token: string | null, id: string, requestId: string, approve: boolean): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/join-requests/${requestId}/${approve ? "approve" : "decline"}`, { method: "POST", token });
}

/** 디스코드 계정 연결 — OAuth(identify, guilds.join) 콜백 후 서버가 저장. 목업은 1.1초 뒤 연결됨 */
export async function linkDiscord(token: string | null): Promise<{ handle: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 1100));
    return { handle: "winterbear#2041" };
  }
  return request<{ handle: string }>("/api/me/discord", { method: "POST", token });
}

/* ─────────── 클랜 관리 ─────────── */

/** GET /api/clans/me/manage — 내가 클랜장·운영진인 클랜. 아니면 null */
export async function getMyManagedClan(
  token: string | null
): Promise<{ clan: ClanProfile; requests: ManageJoinRequest[]; myRole: "leader" | "staff"; myPlayerId: string } | null> {
  if (USE_MOCK) return { clan: structuredClone(mockClanProfile), requests: structuredClone(mockManageRequests), myRole: "leader", myPlayerId: "pl-301" };
  try {
    return await request("/api/clans/me/manage", { token });
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/** PATCH /api/clans/{id} — 모집 설정 · 초대 링크는 운영진도, 이름·태그·소개·정기 활동은 클랜장만. 이름·태그는 월 1회 */
export async function updateClanSettings(token: string | null, id: string, body: Partial<ClanSettings>): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}`, { method: "PATCH", token, body: JSON.stringify(body) });
}

/** GET /api/clans/{id}/discord — 봇이 클랜 디스코드 서버에 아직 있는지 (클랜장 · 운영진, 아니면 403 → null) */
export async function getClanDiscordStatus(token: string | null, id: string): Promise<ClanDiscordStatus | null> {
  if (USE_MOCK) return { serverId: "1129…4471", name: "Busan Barrier 🛡", members: 38, botPresent: true };
  try {
    return await request<ClanDiscordStatus>(`/api/clans/${id}/discord`, { token });
  } catch (e) {
    if (e instanceof ApiError && (e.status === 403 || e.status === 404)) return null;
    throw e;
  }
}

/** 봇 다시 초대 — 서버가 클랜 서버를 미리 고른 디스코드 화면으로 보냄 → /me/clan?discord=invited | error&code=… */
export function clanBotInviteUrl(clanId: string, back = "/me/clan") {
  return apiNavUrl(`/api/clans/discord/invite?clanId=${encodeURIComponent(clanId)}&redirect=${encodeURIComponent(back)}`);
}

/** POST /api/clans/{id}/divisions { game, server } — 클랜장만. 운영팀 심사 뒤 팀이 열려요 (그전엔 어디에도 안 보임) */
export async function addClanDivision(token: string | null, id: string, body: { game: string; server: ClanServer }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/divisions`, { method: "POST", token, body: JSON.stringify(body) });
}

/** PATCH /api/clans/{id}/members/{playerId} { role } — 클랜장만 */
export async function setClanMemberRole(token: string | null, id: string, playerId: string, role: Exclude<ClanRole, "LEADER">): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/members/${playerId}`, { method: "PATCH", token, body: JSON.stringify({ role }) });
}

/** DELETE /api/clans/{id}/members/{playerId} — 디스코드 클랜원 역할도 회수 */
export async function kickClanMember(token: string | null, id: string, playerId: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/members/${playerId}`, { method: "DELETE", token });
}

/** DELETE /api/clans/{id}/members/me — 클랜원 · 운영진 본인 탈퇴 (클랜장은 409 LEADER_CANNOT_LEAVE).
 *  모든 게임 팀 명단에서 빠지고, 팀장이었다면 그 팀 팀장은 클랜장으로 */
export async function leaveClan(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/members/me`, { method: "DELETE", token });
}

/** POST /api/clans/{id}/transfer { playerId } — 나는 운영진이 됩니다 */
export async function transferClanLeader(token: string | null, id: string, playerId: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}/transfer`, { method: "POST", token, body: JSON.stringify({ playerId }) });
}

/** DELETE /api/clans/{id} — 클랜장만 · 되돌릴 수 없음 */
export async function disbandClan(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${id}`, { method: "DELETE", token });
}

/* ─────────── 대전 게시판 ─────────── */

/** GET /api/board?game=&server= — 로그인 없이도, 경기 시간이 지나지 않은 열린 글만 */
export async function getBoardPosts(): Promise<BoardPost[]> {
  if (USE_MOCK) return structuredClone(mockBoardPosts);
  return (await request<ServerBoardPost[]>("/api/board")).map(toBoardPost);
}

/** GET /api/board/games — 클랜 팀이 있는 게임마다 게시판 설정 · 글 · 보는 사람(그 게임 팀 명단)
 *  팀이 없는 선수는 프로필 주 게임 하나. 나머지 게임은 GET /api/board 공개 목록을 읽기 전용으로 붙여요.
 *  로그인 전(401) · 구단 계정(403) · 주 게임 없음([])이면 3개 게임 모두 읽기 전용 */
export async function getBoardGames(token: string | null, mockAs: "leader" | "player" = "leader"): Promise<BoardGameData[]> {
  if (USE_MOCK)
    return [
      { cfg: OW_BOARD, posts: structuredClone(mockBoardPosts), viewer: mockBoardViewers[mockAs] },
      { cfg: VAL_BOARD, posts: structuredClone(mockValBoardPosts), viewer: mockValBoardViewers[mockAs] },
    ];
  let readOnly: NonNullable<BoardViewer["readOnly"]> = "profile";
  try {
    const games = (await request<ServerBoardGameData[]>("/api/board/games", { token })).map(toBoardGame).filter((g): g is BoardGameData => !!g);
    if (games.length > 0) return withOtherBoards(games, await request<ServerBoardPost[]>("/api/board", { token }));
  } catch (e) {
    if (!(e instanceof ApiError) || (e.status !== 401 && e.status !== 403)) throw e;
    readOnly = e.status === 401 ? "login" : "player";
  }
  return publicBoards(await request<ServerBoardPost[]>("/api/board", { token }), readOnly);
}

/** GET /api/board/me — 보는 사람: 클랜장·운영진이면 클랜(명단 포함), 선수면 포지션별 티어 */
export async function getBoardViewer(token: string | null, mockAs: "leader" | "player" = "leader"): Promise<BoardViewer> {
  if (USE_MOCK) return mockBoardViewers[mockAs];
  return toBoardViewer(await request<ServerBoardViewer>("/api/board/me", { token }));
}

/** POST /api/board { game, kind, title, needs, startsAt(UTC ISO), format, body, roster?(상대 구함 ≥5 · 용병 구함 ≥1), minTier? }
 *  용병 지원 글의 티어 · 리그는 서버가 프로필로 정합니다 */
export async function createBoardPost(token: string | null, body: BoardForm): Promise<{ id: string }> {
  if (USE_MOCK) return { id: `n${Date.now()}` };
  return request<{ id: string }>("/api/board", { method: "POST", token, body: JSON.stringify(body) });
}

/** POST /api/board/{id}/apply { position?, message } — 상대 구함(MATCH) 신청이 수락되면 서버가 클랜대전(SCHEDULED)을 만듭니다. — 작성자 사이트 알림 + 디스코드 봇 DM (신청자 디스코드 항상 포함)
 *  디스코드 미연결·DM 꺼짐이면 사이트 알림 + 이메일. 수락되면 양쪽 디스코드 공개 */
export async function applyBoardPost(token: string | null, id: string, body: { position?: BoardPosition; message: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/board/${id}/apply`, { method: "POST", token, body: JSON.stringify(body) });
}

/** DELETE /api/board/{id}/apply — 수락 전 신청 취소 */
export async function cancelBoardApply(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/board/${id}/apply`, { method: "DELETE", token });
}

/* ─────────── 클랜대전 ─────────── */

/** GET /api/clan-wars/me — 클랜의 게임 팀마다 레이팅 · 리그 순위 + 진행 중 대전 + 기록 + 팀 명단.
 *  클랜장 · 운영진 · 팀장이 아니면(관리하는 승인 클랜이 없으면) 서버가 404 → null */
export async function getClanWar(token: string | null): Promise<ClanWarData | null> {
  if (USE_MOCK) return structuredClone(mockClanWar);
  try {
    return toClanWar(await request<ServerClanWarData>("/api/clan-wars/me", { token }));
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

// 대전 만들기는 대전 게시판 상대 구함 수락(POST /api/inbox/{id}/accept)으로만 — POST /api/clan-wars 는 없어요

/** POST /api/clan-wars/{id}/accept · /decline · DELETE /api/clan-wars/{id} (보낸 신청 취소) */
export async function acceptClanWar(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/accept`, { method: "POST", token });
}
export async function declineClanWar(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/decline`, { method: "POST", token });
}
export async function cancelClanWar(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}`, { method: "DELETE", token });
}

/** PUT /api/clan-wars/{id}/lineup { members } — 탱1 딜2 힐2 + 교체 2 · 평균 티어가 리그보다 2단계 이상 높으면 서버도 거절 */
export async function saveClanWarLineup(token: string | null, id: string, members: string[]): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/lineup`, { method: "PUT", token, body: JSON.stringify({ members }) });
}

/** POST /api/clan-wars/{id}/report { score } — 우리 기준 세트 스코어. 상대 입력과 같으면 확정(레이팅 반영), 다르면 DISPUTE */
export async function reportClanWar(token: string | null, id: string, score: string, screenshots: string[] = []): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/report`, { method: "POST", token, body: JSON.stringify({ score, screenshots }) });
}

/** POST /api/clan-wars/{id}/reschedule { at, message } — 받은 신청이면 역제안(OUTGOING), 잡힌 경기면 변경 요청(req).
 *  local 은 내 컴퓨터 시간대 "2026-10-20T21:00" → UTC ISO 로 바꿔 보내요 */
export async function proposeClanWarTime(token: string | null, id: string, local: string, message: string): Promise<void> {
  if (USE_MOCK) return;
  const at = new Date(local).toISOString();
  await request<void>(`/api/clan-wars/${id}/reschedule`, { method: "POST", token, body: JSON.stringify({ at, message }) });
}

/** POST /api/clan-wars/{id}/cancel-request { reason } — 상대 동의가 있어야 취소 · 경기 2시간 전부터 불가 */
export async function requestClanWarCancel(token: string | null, id: string, reason: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/cancel-request`, { method: "POST", token, body: JSON.stringify({ reason }) });
}

/** POST /api/clan-wars/{id}/request/answer { accept } — 상대가 보낸 변경 · 취소 요청에 답 · DELETE …/request 로 내 요청 철회 */
export async function answerClanWarRequest(token: string | null, id: string, accept: boolean): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/request/answer`, { method: "POST", token, body: JSON.stringify({ accept }) });
}
export async function withdrawClanWarRequest(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/request`, { method: "DELETE", token });
}

/** POST /api/clan-wars/{id}/no-show { text, screenshots } — 상대가 24시간 안에 소명하지 않으면 몰수승 */
export async function reportClanWarNoShow(token: string | null, id: string, text: string, screenshots: string[]): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/no-show`, { method: "POST", token, body: JSON.stringify({ text, screenshots }) });
}

/** POST /api/clan-wars/{id}/no-show/explain { text, screenshots } — 신고당한 팀이 24시간 안에 한 번 (글 필수, 스크린샷 5장까지) */
export async function explainClanWarNoShow(token: string | null, id: string, text: string, screenshots: string[]): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clan-wars/${id}/no-show/explain`, { method: "POST", token, body: JSON.stringify({ text, screenshots }) });
}

/* ─────────── 클랜 찾기 ─────────── */

/** GET /api/clans?game=&server=&league=&recruiting=&q=&sort= — 인증 클랜만. 지금은 전체를 받아 화면에서 거릅니다 */
export async function getClanList(): Promise<ListClan[]> {
  if (USE_MOCK) return structuredClone(mockClanList);
  return request<ListClan[]>("/api/clans");
}

/* ─────────── 신청함 ─────────── */

/** GET /api/inbox — 받은 · 보낸 신청. discord 는 볼 수 있을 때만 (받은 신청: 항상 · 보낸 신청: 상대가 수락한 뒤) */
export async function getInbox(token: string | null): Promise<InboxItem[]> {
  if (USE_MOCK) return structuredClone(mockInbox);
  return request<InboxItem[]>("/api/inbox", { token });
}

/** GET /api/inbox/count — 답을 기다리는 받은 신청 수 (헤더 배지) */
export async function getInboxCount(token: string | null): Promise<number> {
  if (USE_MOCK) return mockInbox.filter((x) => x.box === "received" && x.status === "PENDING").length;
  const res = await request<{ pending: number }>("/api/inbox/count", { token });
  return res.pending;
}

/** POST /api/inbox/{id}/accept — 내 디스코드를 신청자에게 공개 + 사이트 알림 · 디스코드 DM */
export async function acceptInboxItem(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/inbox/${id}/accept`, { method: "POST", token });
}

/** POST /api/inbox/{id}/decline — 신청자에게는 '마감됨'으로만 보여요 */
export async function declineInboxItem(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/inbox/${id}/decline`, { method: "POST", token });
}

/** DELETE /api/inbox/{id} — 보낸 신청 취소 · 내 디스코드 다시 가림 */
export async function cancelInboxItem(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/inbox/${id}`, { method: "DELETE", token });
}

/* ─────────── 대전 분쟁 판정 ─────────── */

/** GET /api/admin/clan-war-disputes — 결과 불일치 · 노쇼 신고 (판정 대기 · 완료) */
export async function getClanWarDisputes(token: string | null): Promise<ClanWarDispute[]> {
  if (USE_MOCK) return structuredClone(mockDisputes);
  return request<ClanWarDispute[]>("/api/admin/clan-war-disputes", { token });
}

/** POST /api/admin/clan-war-disputes/{id}/decide { outcome: A|B|VOID, score?, reason }
 *  A·B: 레이팅 반영 · VOID: 무효(재경기) 또는 노쇼 기각 · 양쪽 알림 + 처리 기록 */
export async function decideClanWarDispute(token: string | null, id: string, body: { outcome: DisputeOutcome; score?: string; reason: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/admin/clan-war-disputes/${id}/decide`, { method: "POST", token, body: JSON.stringify(body) });
}

/* ─────────── 클랜 프로필 목업 ─────────── */

/** 목업: Busan Barrier 는 전체 데이터, 다른 클랜은 클랜 찾기 목록 항목으로 프로필 모양을 채웁니다
 *  (클랜원은 팀 수에 맞춰 몇 명만, 대전 기록은 비움) */
function mockClanFromList(id: string): ClanProfile | null {
  const key = id.toLowerCase();
  if (key === mockClanProfile.clanId || key === mockClanProfile.tag.toLowerCase()) return structuredClone(mockClanProfile);
  if (key === mockManagedClanProfile.clanId || key === mockManagedClanProfile.tag.toLowerCase()) return structuredClone(mockManagedClanProfile);
  const c = mockClanList.find((x) => x.clanId === key || x.tag.toLowerCase() === key);
  if (!c) return null;
  const POS: Record<string, string[]> = {
    "오버워치 2": ["탱커", "딜러", "딜러", "힐러", "힐러"],
    발로란트: ["타격대", "척후대", "감시자", "전략가", "타격대"],
    "리그 오브 레전드": ["탑", "정글", "미드", "원딜", "서포터"],
  };
  const TIER: Record<string, string> = { "오버워치 2": "마스터", 발로란트: "초월자", "리그 오브 레전드": "다이아몬드" };
  const main = c.teams[0];
  const lead = `${c.tag.toLowerCase()}_lead`;
  const members: ClanProfile["members"] = c.teams.flatMap((t, ti) =>
    (POS[t.game] ?? []).map((pos, i) => ({
      playerId: `${c.clanId}-${ti}-${i}`,
      nickname: ti === 0 && i === 0 ? lead : `${c.tag}_${ti + 1}${i + 1}`,
      role: ti === 0 && i === 0 ? "LEADER" : i === 1 ? "STAFF" : "MEMBER",
      position: pos,
      tier: TIER[t.game] ?? "다이아몬드",
      matches: t.wins + t.losses,
      joinedAt: "2026.01",
      games: { [t.game]: [pos, TIER[t.game] ?? "다이아몬드"] },
    }))
  ) as ClanProfile["members"];
  const leagueName = (t: (typeof c.teams)[number]) => (t.placing ? "배치 중" : t.league);
  return {
    ...structuredClone(mockClanProfile),
    clanId: c.clanId,
    tag: c.tag,
    name: c.name,
    game: main.game as ClanProfile["game"],
    server: main.server as ClanProfile["server"],
    intro: c.intro,
    about: c.intro,
    rating: main.rating,
    rank: { value: 0, of: 0 },
    record: { w: main.wins, l: main.losses },
    leaderName: lead,
    discordInvite: undefined,
    recruiting: { open: !!main.want, positions: main.want ?? [], minTier: "다이아몬드", response: "보통 하루 안에 답해요" },
    members,
    divisions: c.teams.map((t, ti) => ({
      game: t.game as ClanProfile["game"],
      server: t.server as ClanProfile["server"],
      leadId: `${c.clanId}-${ti}-0`,
      rating: t.rating,
      league: leagueName(t),
      recruit: t.want ? { open: true, want: t.want, minTier: "다이아몬드" } : { open: false, want: [], minTier: "다이아몬드" },
      record: { w: t.wins, l: t.losses },
      rank: null,
    })),
    matches: [],
    requests: undefined,
    myRequestPending: false,
  };
}

/* ─────────── 공고 · 구단 저장 (폼) ─────────── */

/** 업로드 용도 — 서버가 용도마다 최대 크기 · 형식 · 공개 여부를 다르게 봅니다 (lftall-api UploadPurpose)
 *  AVATAR 5MB · ORG_LOGO · CLAN_LOGO 5MB · 나머지 10MB. VERIFY_DOC 는 비공개(관리자만), APPLY_FILE(지원서 파일 답)은
 *  비공개 — 올린 본인과 지원을 받은 구단만 /api/applications/files/{id} 로 열어요. 배너는 uploadBannerImage */
export type UploadPurpose =
  | "AVATAR"
  | "HIGHLIGHT"
  | "ORG_LOGO"
  | "CLAN_LOGO"
  | "VERIFY_DOC"
  | "POSTING_IMAGE"
  | "RECRUIT_IMAGE"
  | "WAR_SHOT"
  | "APPLY_FILE"
  | "TOURNAMENT_POSTER";

/** 4MB 넘는 파일 안내 — PDF 는 줄일 수 없어서 따로 */
const TOO_LARGE_TEXT = (f: File) =>
  f.type === "application/pdf" ? "PDF 는 4MB 까지 올릴 수 있어요. 이미지로 캡처해서 올려 주세요" : "파일이 너무 커요. 4MB 이하로 줄여서 올려 주세요";

/** POST /api/uploads (multipart: file · purpose) → { url } — 공고 이미지 · 구단 로고 · 인증 서류 · 프로필 사진 · 결과 스크린샷 공용
 *  목업은 브라우저 미리보기 URL 을 그대로 돌려줍니다 */
export async function uploadFile(token: string | null, original: File, purpose: UploadPurpose): Promise<string> {
  if (USE_MOCK) return URL.createObjectURL(original);
  // Vercel 을 거치면 4.5MB 넘는 요청은 서버에 닿지 않아요 → 큰 이미지는 먼저 줄이고, 그래도 크면 여기서 안내 (#97)
  const file = await shrinkForUpload(original);
  if (file.size > UPLOAD_LIMIT_BYTES) throw new ApiError(413, TOO_LARGE_TEXT(file), "FILE_TOO_LARGE");
  const body = new FormData();
  body.append("file", file);
  body.append("purpose", purpose);
  const res = await fetch("/api/uploads", { method: "POST", body, headers: token ? { Authorization: `Bearer ${token}` } : undefined });
  if (!res.ok) {
    if (res.status === 413) throw new ApiError(413, TOO_LARGE_TEXT(file), "FILE_TOO_LARGE");
    // 서버 에러 { code, message } — 예: FILE_TOO_LARGE, UNSUPPORTED_FILE_TYPE
    const err = await res.json().catch(() => ({}) as Record<string, unknown>);
    throw new ApiError(res.status, (err.message as string) ?? "파일을 올리지 못했어요", (err.code as string) ?? "UPLOAD_FAILED");
  }
  return ((await res.json()) as { url: string }).url;
}

/** 등록 POST /api/postings · 수정 PATCH /api/postings/{id} — ORG 토큰, 본인 구단 공고만 */
export async function savePosting<T extends object>(token: string | null, values: T, postingId?: string): Promise<{ postingId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { postingId: postingId ?? `p${Date.now()}` };
  }
  return request<{ postingId: string }>(postingId ? `/api/postings/${postingId}` : "/api/postings", {
    method: postingId ? "PATCH" : "POST",
    token,
    body: JSON.stringify(values),
  });
}

/** DELETE /api/postings/{id} — 받은 지원 내역도 함께 지워집니다 */
export async function deletePosting(token: string | null, postingId: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/postings/${postingId}`, { method: "DELETE", token });
}

/** PATCH /api/postings/{id}/close · /reopen */
export async function setPostingClosed(token: string | null, postingId: string, closed: boolean): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/postings/${postingId}/${closed ? "close" : "reopen"}`, { method: "PATCH", token });
}

/** 등록 POST /api/orgs (성공하면 세션 role 이 ORG) · 수정 PATCH /api/orgs/{id}
 *  인증 자료 파일은 uploadFile(…, "VERIFY_DOC") 로 먼저 올리고 URL 을 verifyFileUrl 에 넣어 보냅니다
 *  verify 가 BUSINESS · LEAGUE 면 같은 요청으로 인증 신청까지 (심사 중이면 409 VERIFICATION_PENDING) */
export async function saveOrg<T extends object>(token: string | null, values: T, orgId?: string): Promise<{ orgId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { orgId: orgId ?? "o1" };
  }
  return request<{ orgId: string }>(orgId ? `/api/orgs/${orgId}` : "/api/orgs", {
    method: orgId ? "PATCH" : "POST",
    token,
    body: JSON.stringify(values),
  });
}

/* ─────────── 클랜원 모집 글 ─────────── */

/** GET /api/clans/me/brief — 글쓰기 머리말 · 우리 클랜 게임 표시용 (클랜장 · 운영진) */
export async function getRecruitClan(token: string | null): Promise<RecruitClanBrief> {
  if (USE_MOCK) return mockRecruitClan;
  return request<RecruitClanBrief>("/api/clans/me/brief", { token });
}

/** 등록 POST /api/clans/{clanId}/recruits · 수정 PATCH /api/clans/{clanId}/recruits/{recruitId}
 *  status DRAFT(임시저장) | OPEN(게시). imageUrl 은 uploadFile 로 먼저 올린 주소 · 원본 가로세로도 함께 */
export async function saveRecruit(
  token: string | null,
  clanId: string,
  values: RecruitFormValues & { status: "DRAFT" | "OPEN"; closesAt: string | null },
  recruitId?: string
): Promise<{ recruitId: string }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 500));
    return { recruitId: recruitId ?? `rc${Date.now()}` };
  }
  return request<{ recruitId: string }>(recruitId ? `/api/clans/${clanId}/recruits/${recruitId}` : `/api/clans/${clanId}/recruits`, {
    method: recruitId ? "PATCH" : "POST",
    token,
    body: JSON.stringify(values),
  });
}

/** GET /api/clans/{clanId}/recruits?status=ALL — 클랜 관리 · 모집 글 탭 (게시 중 · 임시저장 · 마감, 클랜장 · 운영진) */
export async function getClanRecruits(token: string | null, clanId: string): Promise<MyRecruitRow[]> {
  if (USE_MOCK) return structuredClone(mockMyRecruits);
  return request<MyRecruitRow[]>(`/api/clans/${clanId}/recruits?status=ALL`, { token });
}

/** DELETE /api/clans/{clanId}/recruits/{recruitId} · POST …/close (먼저 마감) */
export async function deleteRecruit(token: string | null, clanId: string, recruitId: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${clanId}/recruits/${recruitId}`, { method: "DELETE", token });
}
export async function closeRecruit(token: string | null, clanId: string, recruitId: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/clans/${clanId}/recruits/${recruitId}/close`, { method: "POST", token });
}

/** GET /api/recruits — 게시 중(OPEN)인 모집 글, 최근 등록 순. 필터는 화면에서 (서버는 ?game=&server=&act=&cond=&q=) */
export async function getRecruits(sort?: string | null): Promise<RecruitListItem[]> {
  if (USE_MOCK) return structuredClone(mockRecruitList);
  // sort = "popular" 이면 인기순 (#129), 없으면 최근 등록 순
  return request<RecruitListItem[]>(sort ? `/api/recruits?sort=${sort}` : "/api/recruits");
}

/** GET /api/recruits/{id} — 없거나 내려간 글이면 null */
export async function getRecruit(token: string | null, id: string, mockAsOwner = false): Promise<RecruitDetail | null> {
  if (USE_MOCK) return mockRecruitDetail(id, mockAsOwner) ?? mockManagedRecruit(id)?.recruit ?? null;
  try {
    return await request<RecruitDetail>(`/api/recruits/${id}`, { token });
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/** POST /api/recruits/{id}/join { interestGames, message } — 신청함(가입)으로 · 신청자 디스코드 공개 */
export async function sendRecruitJoin(token: string | null, id: string, body: { interestGames: string[]; message: string }): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/recruits/${id}/join`, { method: "POST", token, body: JSON.stringify(body) });
}

/** DELETE /api/recruits/{id}/join — 승인 전 신청 취소 · 디스코드 다시 가림 */
export async function cancelRecruitJoin(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/recruits/${id}/join`, { method: "DELETE", token });
}

/** GET /api/clans/me/role — 내 클랜 역할 (없으면 null). 모집 글 쓰기 버튼 · 관리 메뉴 표시용
 *  서버 컴포넌트에서는 쿠키(lftall_session)로 판단합니다 */
export async function getMyClanRole(token: string | null): Promise<"LEADER" | "STAFF" | "MEMBER" | null> {
  if (USE_MOCK) return "LEADER";
  try {
    const r = await request<{ role: "LEADER" | "STAFF" | "MEMBER" | null }>("/api/clans/me/role", { token });
    return r.role;
  } catch {
    return null;
  }
}

/** PATCH /api/board/{id} — 내 글 수정 (종류는 못 바꿈). 신청한 사람에게 "글이 수정됐어요" 알림 */
export async function updateBoardPost(token: string | null, id: string, body: BoardForm): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/board/${id}`, { method: "PATCH", token, body: JSON.stringify(body) });
}

/** POST /api/board/{id}/close — "구했어요 · 마감". 받은 신청은 마감됨으로 */
export async function closeBoardPost(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/board/${id}/close`, { method: "POST", token });
}

/* ─────────── 지원자 처리 (구단) ─────────── */

/** PATCH /api/org/postings/{postingId}/applications/{applicationId} { status }
 *  응답 notified: 이번 변경으로 선수에게 보낸 알림 (보류 · 검토 중 · 같은 결과 다시 = null)
 *  합격: 사이트 알림 + 디스코드 DM "지원 결과: 합격" · 불합격: 사이트 알림 "지원이 마감됐어요"
 *  결과가 뒤집히면 "결과 변경" 알림을 한 번 더 — 지원 건마다 보낸 알림을 기록해 같은 알림은 막습니다 */
export async function setApplicationStatus(
  token: string | null,
  postingId: string,
  applicationId: string,
  status: "REVIEW" | "HOLD" | "PASS" | "FAIL"
): Promise<{ notified: { kind: "PASS" | "FAIL"; at: string } | null }> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 300));
    return { notified: null };
  }
  return request(`/api/org/postings/${postingId}/applications/${applicationId}`, { method: "PATCH", token, body: JSON.stringify({ status }) });
}

/** PUT /api/org/postings/{postingId}/applications/{applicationId}/memo { memo } — 구단 안에서만 보임 · 빈 값이면 삭제 */
export async function saveApplicationMemo(token: string | null, postingId: string, applicationId: string, memo: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/org/postings/${postingId}/applications/${applicationId}/memo`, { method: "PUT", token, body: JSON.stringify({ memo }) });
}

/* ─────────── 내 프로필 저장 ─────────── */

/** PATCH /api/players/{playerId} (본인 · PLAYER 토큰) — 사진 · 하이라이트 썸네일은 uploadFile 로 먼저 올린 주소 */
export async function saveMyProfile(token: string | null, playerId: string, body: Record<string, unknown>): Promise<void> {
  if (USE_MOCK) {
    await new Promise((r) => setTimeout(r, 400));
    return;
  }
  await request<void>(`/api/players/${playerId}`, { method: "PATCH", token, body: JSON.stringify(body) });
}

/* ─────────── 알림 ─────────── */

/** 알림 한 번에 받는 개수 — 서버도 50개씩 */
export const NOTIFICATION_PAGE = 50;

/** GET /api/notifications?cursor= — 최신순 50개 · 90일 보관 · 사이트 알림은 설정과 상관없이 항상 쌓임.
 *  cursor = 지금까지 받은 마지막 알림 id → 그보다 오래된 50개 */
export async function getNotifications(token: string | null, cursor?: string): Promise<AppNotification[]> {
  if (USE_MOCK) return cursor ? [] : mockNotifications();
  const q = cursor ? `?cursor=${encodeURIComponent(cursor)}` : "";
  return request<AppNotification[]>(`/api/notifications${q}`, { token });
}

/** POST /api/notifications/{id}/read */
export async function markNotificationRead(token: string | null, id: string): Promise<void> {
  if (USE_MOCK) return;
  await request<void>(`/api/notifications/${id}/read`, { method: "POST", token });
}

/** POST /api/notifications/read-all */
export async function markAllNotificationsRead(token: string | null): Promise<void> {
  if (USE_MOCK) return;
  await request<void>("/api/notifications/read-all", { method: "POST", token });
}

/* ─────────── 대회 게시판 (lftall-api #146) ─────────── */

export const tournaments = {
  /** GET /api/tournaments — 승인 · 안 숨긴 글만. 모집 중은 신청 마감 가까운 순, 마감 · 취소는 뒤에서 최근 마감 순 (size 기본 20 · 최대 50) */
  list: async (f: TournamentFilter = {}): Promise<Page<TournamentCard>> => {
    const size = f.size ?? 20;
    const page = f.page ?? 0;
    if (USE_MOCK) {
      const all = mockTournamentList(f);
      return { content: all.slice(page * size, page * size + size), page, size, totalElements: all.length };
    }
    const qs = new URLSearchParams();
    if (f.badge) qs.set("badge", f.badge);
    if (f.game) qs.set("game", f.game);
    if (f.excludeClosed) qs.set("excludeClosed", "true");
    if (f.sort && f.sort !== "default") qs.set("sort", f.sort);
    qs.set("page", String(page));
    qs.set("size", String(size));
    return request<Page<TournamentCard>>(`/api/tournaments?${qs}`);
  },
  /** GET /api/tournaments/me — 로그인. 내가 올린 글 전부 (상태 · 반려 사유 · 숨김) */
  mine: async (token: string | null): Promise<MyTournament[]> => {
    if (USE_MOCK) return mockMyTournaments;
    return request<MyTournament[]>("/api/tournaments/me", { token });
  },
  /** GET /api/tournaments/{id} — 승인 전 · 반려 · 숨김 글은 등록자 · 관리자만 (그 외 404) */
  get: async (id: string, token: string | null = null): Promise<TournamentDetail> => {
    if (USE_MOCK) {
      const t = mockTournamentDetails.find((x) => x.id === id);
      if (!t) throw new ApiError(404, "대회 글을 찾을 수 없어요", "NOT_FOUND");
      return t;
    }
    return request<TournamentDetail>(`/api/tournaments/${id}`, { token });
  },
  /** POST /api/tournaments → 201 { id } — 로그인한 회원 누구나 → 승인 대기 (관리자는 바로 공개). 24시간 10건 넘으면 429 TOO_MANY_TOURNAMENTS */
  create: async (token: string | null, form: TournamentForm): Promise<{ id: string }> => {
    if (USE_MOCK) {
      await new Promise((r) => setTimeout(r, 400));
      return { id: `t${Date.now()}` };
    }
    return request<{ id: string }>("/api/tournaments", { method: "POST", token, body: JSON.stringify(form) });
  },
  /** PATCH /api/tournaments/{id} → 204 — 등록자만. 원문 · 신청 링크가 바뀌거나 반려 글을 고치면 다시 승인 대기 */
  update: async (token: string | null, id: string, form: TournamentForm): Promise<void> => {
    if (USE_MOCK) return void (await new Promise((r) => setTimeout(r, 400)));
    await request<void>(`/api/tournaments/${id}`, { method: "PATCH", token, body: JSON.stringify(form) });
  },
  /** POST /api/tournaments/{id}/cancel → 204 — 등록자 「대회 취소」 표시 (본인 삭제는 없음) */
  cancel: async (token: string | null, id: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/tournaments/${id}/cancel`, { method: "POST", token });
  },
  /** POST /api/tournaments/tips → 201 { id } — 대회 공유하기 (#150). 로그인한 회원 누구나, 원문 https, 메모 200자, 24시간 10건 넘으면 429 TOO_MANY_TIPS */
  share: async (token: string | null, form: TipForm): Promise<{ id: string }> => {
    if (USE_MOCK) return { id: "tp-new" };
    return request<{ id: string }>("/api/tournaments/tips", { method: "POST", token, body: JSON.stringify(form) });
  },
  /** GET /api/tournaments/tips/me — 내가 공유한 대회 (최근 순) */
  myShares: async (token: string | null): Promise<MyTip[]> => {
    if (USE_MOCK) return mockMyTips;
    return request<MyTip[]>("/api/tournaments/tips/me", { token });
  },
};

/* ─────────── 관리자 대회 관리 (lftall-api #146) — 비관리자는 404, 모든 처리는 처리 기록에 ─────────── */

export const adminTournaments = {
  /** GET /api/admin/tournaments?status= — PENDING 은 오래된 순, 최대 200 */
  list: async (token: string | null, status: AdminTournamentTab): Promise<AdminTournament[]> => {
    if (USE_MOCK) return mockAdminTournaments.filter((t) => tabOf(t) === status);
    return request<AdminTournament[]>(`/api/admin/tournaments?status=${status}`, { token });
  },
  /** POST /{id}/approve { memo? } — 대기 · 반려 → 공개. 공개 + 수정됨이면 「수정 확인」, 아니면 409 ALREADY_APPROVED */
  approve: async (token: string | null, id: string, memo?: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/admin/tournaments/${id}/approve`, { method: "POST", token, body: JSON.stringify({ memo: memo || undefined }) });
  },
  /** POST /{id}/reject { reason } — 대기 글만 (409 NOT_PENDING), 사유는 등록자에게 */
  reject: async (token: string | null, id: string, reason: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/admin/tournaments/${id}/reject`, { method: "POST", token, body: JSON.stringify({ reason }) });
  },
  /** POST /{id}/hide { reason } — 409 ALREADY_HIDDEN */
  hide: async (token: string | null, id: string, reason: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/admin/tournaments/${id}/hide`, { method: "POST", token, body: JSON.stringify({ reason }) });
  },
  /** POST /{id}/unhide { memo? } — 409 NOT_HIDDEN */
  unhide: async (token: string | null, id: string, memo?: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/admin/tournaments/${id}/unhide`, { method: "POST", token, body: JSON.stringify({ memo: memo || undefined }) });
  },
  /** DELETE /{id} { reason } — 최고관리자만 (403 SUPER_ONLY) */
  remove: async (token: string | null, id: string, reason: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/admin/tournaments/${id}`, { method: "DELETE", token, body: JSON.stringify({ reason }) });
  },
  /** GET /api/admin/tournament-tips?status= — 공유된 대회 (#150, 최대 200). 글로 올리려면 tournaments.create 에 tipId */
  tips: async (token: string | null, status: TipStatus): Promise<AdminTip[]> => {
    if (USE_MOCK) return mockAdminTips.filter((t) => t.status === status);
    return request<AdminTip[]>(`/api/admin/tournament-tips?status=${status}`, { token });
  },
  /** POST /api/admin/tournament-tips/{id}/close { reason } → 204 — 사유는 공유한 회원에게 (409 TIP_NOT_OPEN) */
  closeTip: async (token: string | null, id: string, reason: string): Promise<void> => {
    if (USE_MOCK) return;
    await request<void>(`/api/admin/tournament-tips/${id}/close`, { method: "POST", token, body: JSON.stringify({ reason }) });
  },
};

/* ─────────── 게임 캐릭터 (lftall-api #163) — 주요 요원 · 영웅 · 챔피언 고르기 · 관리자 캐릭터 관리 ─────────── */

/** 목업에서 관리자가 지운 캐릭터 (새로고침하면 처음으로) */
const mockDeleted = new Set<string>();
const mockAdded: Record<string, GameCharacter[]> = {};
const mockAll = (game: GameTitle) => [...mockCharacters(game), ...(mockAdded[game] ?? [])];

export const characters = {
  /** GET /api/characters?game= — 고를 수 있는 것 (지운 것 빼고, 가나다순). 로그인 없이 */
  list: async (game: GameTitle): Promise<GameCharacter[]> => {
    if (USE_MOCK) return mockAll(game).filter((c) => !mockDeleted.has(`${game}/${c.id}`));
    return request<GameCharacter[]>(`/api/characters?game=${encodeURIComponent(game)}`);
  },
  /** GET /api/admin/characters?game= — 지운 것도 (deleted: true) */
  adminList: async (token: string | null, game: GameTitle): Promise<GameCharacter[]> => {
    if (USE_MOCK) return mockAll(game).map((c) => (mockDeleted.has(`${game}/${c.id}`) ? { ...c, deleted: true } : c));
    return request<GameCharacter[]>(`/api/admin/characters?game=${encodeURIComponent(game)}`, { token });
  },
  /** POST /api/admin/characters { game, name, nameEn, id? } → 201. 지운 id 면 되살림, 같은 이름은 409 CHARACTER_EXISTS */
  add: async (token: string | null, game: GameTitle, name: string, nameEn: string, id?: string): Promise<GameCharacter> => {
    if (USE_MOCK) {
      const slug = id || nameEn.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "");
      const exists = mockAll(game).find((c) => c.id === slug || c.name === name);
      if (exists && !mockDeleted.has(`${game}/${exists.id}`)) throw new ApiError(409, "이미 목록에 있는 캐릭터입니다", "CHARACTER_EXISTS");
      mockDeleted.delete(`${game}/${slug}`);
      const c = { id: slug, name, nameEn };
      if (!exists) mockAdded[game] = [...(mockAdded[game] ?? []), c];
      return c;
    }
    return request<GameCharacter>("/api/admin/characters", {
      method: "POST",
      token,
      body: JSON.stringify({ game, name, nameEn, id: id || undefined }),
    });
  },
  /** DELETE /api/admin/characters/{game}/{id} → 204. 목록에서 빠지고 자동 갱신도 안 살림 */
  remove: async (token: string | null, game: GameTitle, id: string): Promise<void> => {
    if (USE_MOCK) {
      mockDeleted.add(`${game}/${id}`);
      return;
    }
    await request<void>(`/api/admin/characters/${encodeURIComponent(game)}/${id}`, { method: "DELETE", token });
  },
};

/** GET /api/admin/visits/flow — 관리자 「방문 흐름」 (#161, 서버 #173). 모든 관리자, 비관리자는 404 */
export async function getVisitFlow(token: string | null, q: VisitFlowQuery): Promise<VisitFlow> {
  if (USE_MOCK) return mockVisitFlow(q);
  const p = new URLSearchParams();
  if (q.from) p.set("from", q.from);
  if (q.to) p.set("to", q.to);
  if (q.loggedIn !== undefined) p.set("loggedIn", String(q.loggedIn));
  if (q.locale) p.set("locale", q.locale);
  const qs = p.toString();
  return request<VisitFlow>(`/api/admin/visits/flow${qs ? `?${qs}` : ""}`, { token });
}

/** 관리자 「서버 상태」 (#169, 서버 lftall-api #183) — days = 요청 그래프 기간 1~30 */
export async function getServerStatus(token: string | null, days: number): Promise<ServerStatus> {
  if (USE_MOCK) return mockServerStatus(days);
  return request<ServerStatus>(`/api/admin/server-status?days=${days}`, { token });
}
