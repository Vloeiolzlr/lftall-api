// 관리자 영역 — 메뉴 정의 · 대시보드 목업 · 처리 기록 형태.
// 실서비스: GET /api/admin/me (등급) · GET /api/admin/dashboard (series 는 항상 30일, 14일은 화면에서 자름) · GET /api/admin/counts (사이드바 건수)

export type AdminLevel = "SUPER" | "OPERATOR";
export type AdminMe = { adminId: string; name: string; level: AdminLevel };

export type AdminNavItem = { slug: string; label: string; desc: string; count?: number; urgent?: boolean; superOnly?: boolean };
export type AdminNavGroup = { label: string; superOnly?: boolean; items: AdminNavItem[] };

// slug "" = /admin (대시보드), 나머지는 /admin/{slug}
export const ADMIN_NAV: AdminNavGroup[] = [
  {
    label: "개요",
    items: [
      { slug: "", label: "대시보드", desc: "" },
      { slug: "visits", label: "방문 흐름", desc: "방문자가 어느 화면으로 들어와 어디서 떠나는지, 가입 · 지원까지 얼마나 가는지 봅니다." },
      { slug: "server-status", label: "서버 상태", desc: "서버 · DB 사용량, 요청 수 · 에러, 예약 작업, Lightsail 전송량 · R2 사용량을 한눈에 봅니다. 기준을 넘으면 빨간색으로 보여요." },
    ],
  },
  {
    label: "심사 · 처리",
    items: [
      // 심사 · 처리 4개 메뉴의 건수는 GET /api/admin/counts 로 (AdminShell · lib/counts.ts)
      { slug: "verify", label: "구단 인증 심사", desc: "제출된 서류를 보고 승인하거나, 사유를 골라 반려합니다. 반려하면 구단에 재제출 안내가 갑니다." },
      { slug: "clans", label: "클랜 심사", desc: "디스코드 자동 확인을 통과한 클랜 신청을 보고 승인하거나 반려합니다." },
      { slug: "disputes", label: "대전 분쟁", desc: "클랜대전 결과가 엇갈리거나 노쇼 신고가 들어온 대전을 양쪽 증빙을 보고 판정합니다." },
      { slug: "reports", label: "신고 처리", urgent: true, desc: "공고·프로필 신고를 모아 보고 숨김·경고·정지 중 하나로 처리합니다. 처리하면 신고자에게 결과가 안내됩니다." },
    ],
  },
  {
    label: "콘텐츠",
    items: [
      { slug: "postings", label: "공고 관리", desc: "전체 공고를 검색하고 숨김·강제 마감·삭제합니다." },
      { slug: "tournaments", label: "대회 관리", desc: "회원이 올린 대회 글의 원문을 확인하고 승인 · 반려 · 숨김합니다." },
      { slug: "characters", label: "캐릭터 관리", desc: "선수 프로필에서 고르는 영웅 · 요원 · 챔피언 목록입니다. 매일 새 캐릭터가 자동으로 들어오고, 잘못된 건 지우거나 빠진 건 직접 추가합니다." },
      { slug: "managed", label: "대신 올리기", desc: "가입하지 않은 팀 · 클랜의 공고 · 모집 글과 선수 프로필을 허락받고 대신 올리고, 가입하면 넘겨줍니다." },
      { slug: "banners", label: "배너 관리", desc: "홈 히어로·띠 배너와 목록 배너의 이미지·링크·노출 기간·순서를 바꿉니다." },
      { slug: "notices", label: "서비스 공지", desc: "점검·약관 변경 같은 공지를 작성하고, 알림(이메일·디스코드 DM)으로 보낼지 정합니다." },
    ],
  },
  {
    label: "사용자",
    items: [
      { slug: "members", label: "회원 관리", desc: "선수·구단 회원을 검색하고 정지(기간 선택)·정지 해제·탈퇴 처리를 합니다." },
      { slug: "applications", label: "지원 관리", desc: "누가 어느 공고에 지원했는지 최근순으로 봅니다. 지원서를 열면 처리 기록에 남습니다." },
      { slug: "notification-logs", label: "알림 발송 기록", desc: "회원에게 간 사이트 알림 · 디스코드 DM · 이메일이 갔는지, 안 갔으면 왜인지 봅니다 (최근 90일)." },
    ],
  },
  {
    label: "시스템",
    superOnly: true,
    items: [
      { slug: "admins", label: "관리자 계정", superOnly: true, desc: "관리자를 초대하고 최고관리자 / 운영자 등급을 정합니다. 최고관리자만 볼 수 있습니다." },
      { slug: "audit", label: "처리 기록", superOnly: true, desc: "모든 관리자 처리 이력을 기간·관리자·처리 종류로 걸러 봅니다. 최고관리자만 볼 수 있습니다." },
    ],
  },
];

export const ADMIN_ITEMS = ADMIN_NAV.flatMap((g) => g.items);

/** 서버 시각(ISO UTC)을 보는 사람 시간대로 — "10.05 14:22", withYear 면 "2026.10.05 14:22".
 *  서버 화면과 브라우저의 시간대가 다를 수 있으니 표시하는 곳에 suppressHydrationWarning 을 붙여 주세요. */
export function adminTime(iso?: string | null, withYear = false) {
  if (!iso) return "-";
  const d = new Date(iso);
  if (Number.isNaN(+d)) return iso;
  const p = (n: number) => String(n).padStart(2, "0");
  const md = `${p(d.getMonth() + 1)}.${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  return withYear ? `${d.getFullYear()}.${md}` : md;
}
export const findAdminItem = (slug: string) => ADMIN_ITEMS.find((i) => i.slug === slug);

/* ─────────── 대시보드 ─────────── */

/** visit = 하루 방문자 수 (같은 사람은 하루 1명, lftall-api #98) */
export type Metric = "signup" | "posting" | "apply" | "visit";
export type AuditTone = "approve" | "reject" | "suspend" | "hide" | "banner";

export interface AdminDashboard {
  /** 한국 날짜 "2026-10-05" — 화면에서 "2026.10.05 (월)" 로 */
  today: string;
  /** flag 는 0 이면 없음 */
  todos: { key: "verify" | "reports" | "members" | "tournaments"; label: string; value: number; flag?: string; note: string; cta: string }[];
  /** 최근 30일 일별 값 — 마지막이 오늘 */
  series: Record<Metric, number[]>;
  activePostings: { value: number; deltaPct: number };
  verifyQueue: { orgId: string; initials: string; name: string; meta: string; ageDays: number }[];
  /** meta = "신고 3", firstAt = 첫 신고 시각 (ISO UTC) → 화면에서 "2시간 전" 을 붙임 */
  reportQueue: { reportId: string; kind: "공고" | "프로필" | "구단" | "모집"; reason: string; urgent: boolean; meta: string; target: string; firstAt?: string }[];
  /** 최근 처리 5건 — time 은 ISO UTC. 운영자는 본인 처리만, 최고관리자는 전체 */
  audit: { id: string; time: string; actor: string; action: string; tone: AuditTone; target: string; note: string }[];
}

export const mockAdminMe: AdminMe = { adminId: "ad-1", name: "준호", level: "SUPER" };

export const mockAdminDashboard: AdminDashboard = {
  today: "2026-10-05",
  todos: [
    { key: "verify", label: "구단 인증 심사", value: 4, flag: "3일 경과 1", note: "가장 오래된 신청 · 10.02", cta: "심사하기" },
    { key: "reports", label: "신고 처리", value: 7, flag: "긴급 2", note: "연락처 외부 유도 · 사칭 의심", cta: "검토하기" },
    { key: "members", label: "정지 만료 예정", value: 2, note: "오늘 자정에 자동 해제됩니다", cta: "확인" },
  ],
  series: {
    signup: [12, 9, 14, 11, 18, 22, 16, 13, 17, 21, 19, 26, 24, 28, 15, 18, 20, 23, 19, 25, 27, 22, 30, 26, 29, 31, 24, 33, 35, 32],
    posting: [3, 2, 4, 3, 5, 6, 4, 3, 5, 4, 6, 7, 5, 8, 4, 5, 6, 5, 7, 6, 8, 7, 9, 6, 8, 10, 7, 9, 11, 9],
    apply: [21, 18, 25, 22, 30, 34, 27, 24, 31, 36, 33, 41, 38, 44, 29, 32, 37, 35, 40, 43, 39, 46, 48, 42, 47, 52, 45, 51, 56, 53],
    visit: [140, 122, 151, 138, 176, 203, 188, 160, 172, 195, 181, 224, 210, 236, 168, 179, 192, 185, 207, 221, 199, 238, 246, 219, 233, 258, 227, 249, 271, 262],
  },
  activePostings: { value: 86, deltaPct: 6 },
  verifyQueue: [
    { orgId: "o7", initials: "BSB", name: "Busan Barrier", meta: "오버워치 2 · 아마추어 · 서류 2개", ageDays: 3 },
    { orgId: "o8", initials: "KOW", name: "KAIST Overwatch", meta: "오버워치 2 · 대학 동아리 · 서류 1개", ageDays: 1 },
    { orgId: "o9", initials: "RDX", name: "Radiant X", meta: "발로란트 · 프로 · 서류 3개", ageDays: 0 },
  ],
  reportQueue: [
    { reportId: "r1", kind: "공고", reason: "연락처 외부 유도", urgent: true, meta: "신고 3", firstAt: "2026-10-05T03:00:00Z", target: "오버워치 2 대리 랭크 구합니다 (급구)" },
    { reportId: "r2", kind: "프로필", reason: "사칭 의심", urgent: true, meta: "신고 2", firstAt: "2026-10-05T00:00:00Z", target: "Faker_real · 리그 오브 레전드" },
    { reportId: "r3", kind: "공고", reason: "허위 정보", urgent: false, meta: "신고 1", firstAt: "2026-10-04T05:00:00Z", target: "연봉 1억 보장 발로란트 프로팀 모집" },
  ],
  audit: [
    { id: "l1", time: "2026-10-05T05:22:00Z", actor: "운영자 민지", action: "승인", tone: "approve", target: "구단 인증 · Overclock Seoul", note: "사업자등록증 확인" },
    { id: "l2", time: "2026-10-05T04:08:00Z", actor: "운영자 민지", action: "숨김", tone: "hide", target: "공고 · 주말 대회 팀 서브탱커 구합니다", note: "신고 3건 · 연락처 외부 유도" },
    { id: "l3", time: "2026-10-05T02:40:00Z", actor: "최고관리자 준호", action: "정지 7일", tone: "suspend", target: "회원 · spam_ow", note: "반복 스팸 공고" },
    { id: "l4", time: "2026-10-04T09:15:00Z", actor: "운영자 서연", action: "반려", tone: "reject", target: "구단 인증 · Team Nightfall", note: "서류 식별 불가 — 재제출 요청" },
    { id: "l5", time: "2026-10-04T07:02:00Z", actor: "최고관리자 준호", action: "배너 교체", tone: "banner", target: "홈 히어로 2번", note: "OWCS 시즌 3 키비주얼 · 10.20까지" },
  ],
};
