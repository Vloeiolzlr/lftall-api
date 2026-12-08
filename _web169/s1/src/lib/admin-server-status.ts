// 관리자 「서버 상태」 — 데이터 형태 · 목업 · 화면 문구 (lftall-web #169, 서버 lftall-api #183)
// 실서비스: GET /api/admin/server-status?days=7 (모든 관리자, days 1~30). 크기는 바이트, 비율은 0~1, 시각은 UTC ISO

export interface ServerJvm {
  startedAt: string;
  uptimeSeconds: number;
  javaVersion: string;
  cpus: number;
  /** 서버(컨테이너) 전체 CPU 0~1, 모르면 null */
  cpu: number | null;
  /** 이 앱 CPU 0~1 */
  processCpu: number | null;
  /** 컨테이너 메모리 한도 · 남은 양 */
  memoryTotal: number;
  memoryFree: number;
  heapUsed: number;
  /** 마지막 GC 직후 남은 힙 — 실제로 쓰는 양에 가까움 (경고 기준) */
  heapAfterGc: number;
  heapMax: number;
  threads: number;
}

export interface ServerDisk {
  path: string;
  totalBytes: number;
  freeBytes: number;
}

export interface DbTable {
  name: string;
  bytes: number;
  /** 추정 행 수 */
  rows: number;
}

export interface DbLongQuery {
  pid: number;
  startedAt: string | null;
  seconds: number;
  state: string;
  query: string;
}

export interface ServerDb {
  sizeBytes: number;
  tables: DbTable[];
  connections: { active: number; idle: number; total: number; max: number };
  /** 앱 연결 풀. waiting = 연결을 기다리는 요청 */
  pool: { active: number; idle: number; total: number; max: number; waiting: number } | null;
  longQueries: DbLongQuery[];
  cacheHitRatio: number | null;
}

export interface TrafficHour {
  hourAt: string;
  requests: number;
  clientErrors: number;
  serverErrors: number;
}

export interface RouteStat {
  method: string;
  /** 주소 모양 (예: /api/postings/{id}). UNMATCHED = 없는 주소 · 막힌 요청 */
  route: string;
  requests: number;
  serverErrors: number;
  avgMs: number;
  maxMs: number;
}

export interface ServerTraffic {
  days: number;
  /** 시간별 (빈 시간은 0, 지금 시간까지) */
  hours: TrafficHour[];
  total: TrafficHour;
  last24h: TrafficHour;
  slowRoutes: RouteStat[];
  busyRoutes: RouteStat[];
}

export type JobStatus = "RUNNING" | "OK" | "FAILED";

export interface ServerJob {
  /** 클래스.메서드 (예: BoardJob.run) */
  id: string;
  lock: string | null;
  lastStartAt: string | null;
  /** 서버가 켜진 뒤 마지막 결과. null = 켜진 뒤 아직 안 돎 */
  status: JobStatus | null;
  error: string | null;
  nextAt: string | null;
}

export type UsageStatus = "NOT_CONFIGURED" | "PENDING" | "OK" | "ERROR";

export interface LightsailUsage {
  status: UsageStatus;
  fetchedAt: string | null;
  error: string | null;
  failedAt: string | null;
  instance: string | null;
  quotaBytes: number | null;
  monthInBytes: number;
  monthOutBytes: number;
  /** 이번 달 기록이 있는 첫 날 YYYY-MM-DD (기능 시작 전 날은 빠짐) */
  since: string | null;
}

export interface R2Usage {
  status: UsageStatus;
  fetchedAt: string | null;
  error: string | null;
  failedAt: string | null;
  storageBytes: number | null;
  objectCount: number | null;
  classA: number | null;
  classB: number | null;
  buckets: { name: string; bytes: number; objects: number }[];
  freeStorageBytes: number;
  freeClassA: number;
  freeClassB: number;
}

export type ServerWarning =
  | "DISK_HIGH"
  | "HEAP_HIGH"
  | "DB_CONNECTIONS_HIGH"
  | "POOL_WAITING"
  | "LONG_QUERY"
  | "JOB_FAILED"
  | "ERROR_RATE_HIGH"
  | "LIGHTSAIL_TRANSFER_HIGH"
  | "R2_STORAGE_HIGH"
  | "R2_CLASS_A_HIGH"
  | "R2_CLASS_B_HIGH"
  | "USAGE_FETCH_FAILED";

export interface ServerStatus {
  at: string;
  warnings: ServerWarning[];
  server: { jvm: ServerJvm; disk: ServerDisk };
  db: ServerDb;
  traffic: ServerTraffic;
  jobs: ServerJob[];
  lightsail: LightsailUsage;
  r2: R2Usage;
}

/** 경고 문구 — 모르는 코드는 코드 그대로 */
export const WARNING_TEXT: Record<ServerWarning, string> = {
  DISK_HIGH: "디스크를 80% 넘게 썼어요",
  HEAP_HIGH: "앱 메모리(힙)를 85% 넘게 쓰고 있어요",
  DB_CONNECTIONS_HIGH: "DB 연결이 한도의 80%를 넘었어요",
  POOL_WAITING: "DB 연결을 기다리는 요청이 있어요",
  LONG_QUERY: "5초 넘게 도는 쿼리가 있어요",
  JOB_FAILED: "실패한 예약 작업이 있어요",
  ERROR_RATE_HIGH: "최근 24시간 서버 에러(5xx)가 1%를 넘었어요",
  LIGHTSAIL_TRANSFER_HIGH: "Lightsail 이번 달 전송량이 한도의 80%를 넘었어요",
  R2_STORAGE_HIGH: "R2 저장 용량이 무료 한도의 80%를 넘었어요",
  R2_CLASS_A_HIGH: "R2 쓰기 요청(Class A)이 무료 한도의 80%를 넘었어요",
  R2_CLASS_B_HIGH: "R2 읽기 요청(Class B)이 무료 한도의 80%를 넘었어요",
  USAGE_FETCH_FAILED: "Lightsail · R2 사용량을 가져오지 못했어요",
};

/** 예약 작업 이름 — 모르는 작업은 id 그대로 */
export const JOB_NAME: Record<string, string> = {
  "PurgeJob.run": "탈퇴 회원 정리",
  "ApplicationReminderJob.run": "검토 안 한 지원 알림",
  "ApplyAnswerPurgeJob.run": "지원서 답변 90일 정리",
  "BoardJob.run": "클랜 게시판 정리",
  "CharacterSyncJob.run": "캐릭터 목록 동기화",
  "DeliveryJob.run": "DM · 이메일 보내기",
  "JoinRequestExpireJob.run": "클랜 가입 신청 만료",
  "MemberJob.run": "기간 정지 풀기",
  "NoticeAnnounceJob.run": "공지 디스코드 올리기",
  "NoticeJob.run": "공지 예약 게시 · 종료",
  "PartitionJob.run": "알림 · 기록 파티션 관리",
  "PostingAnnounceJob.run": "새 공고 디스코드 올리기",
  "PostingCloseJob.run": "공고 자동 마감",
  "RecruitCloseJob.run": "클랜 모집 자동 마감",
  "SessionPurgeJob.run": "만료 로그인 정리",
  "TournamentAnnounceJob.run": "대회 디스코드 올리기",
  "TrafficJob.flush": "요청 수 저장",
  "TrafficJob.purge": "요청 기록 30일 정리",
  "UnusedUploadPurgeJob.run": "안 쓰는 파일 정리",
  "UsageFetcher.fetch": "Lightsail · R2 사용량 가져오기",
  "VerifyDocPurgeJob.run": "구단 인증 서류 정리",
  "VisitPurgeJob.run": "방문 기록 정리",
  "WarJob.run": "클랜대전 상태 정리",
};

export const LIGHTSAIL_CONSOLE = "https://lightsail.aws.amazon.com/ls/webapp/home/instances";
export const R2_CONSOLE = "https://dash.cloudflare.com/?to=/:account/r2/overview";

/** 바이트 → 사람이 읽는 크기 (1000 단위, 한도와 같은 기준) */
export function bytes(n: number | null | undefined): string {
  if (n === null || n === undefined) return "-";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let v = n;
  let i = 0;
  while (v >= 1000 && i < u.length - 1) {
    v /= 1000;
    i++;
  }
  return `${v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)} ${u[i]}`;
}

/** 0~1 → "12%" (없으면 -) */
export const ratioText = (v: number | null | undefined) => (v === null || v === undefined ? "-" : `${Math.round(v * 100)}%`);

/** 0~1, 분모가 0 이면 null */
export const ratio = (n: number, of: number | null | undefined) => (of ? n / of : null);

/** 가동 시간 "3일 4시간" */
export function uptime(sec: number): string {
  const d = Math.floor(sec / 86400);
  const h = Math.floor((sec % 86400) / 3600);
  const m = Math.floor((sec % 3600) / 60);
  return d > 0 ? `${d}일 ${h}시간` : h > 0 ? `${h}시간 ${m}분` : `${m}분`;
}

/* ─────────── 목업 ─────────── */

const GB = 1_000_000_000;
const MB = 1_000_000;

export function mockServerStatus(days: number, now = new Date()): ServerStatus {
  const hourMs = 3600_000;
  const cur = Math.floor(now.getTime() / hourMs) * hourMs;
  const hours: TrafficHour[] = Array.from({ length: days * 24 }, (_, i) => {
    const t = cur - (days * 24 - 1 - i) * hourMs;
    const kst = (new Date(t).getUTCHours() + 9) % 24;
    const base = kst >= 1 && kst < 9 ? 40 : 260;
    const requests = Math.round(base + ((i * 37) % 90));
    return { hourAt: new Date(t).toISOString(), requests, clientErrors: Math.round(requests * 0.04), serverErrors: i % 50 === 7 ? 3 : 0 };
  });
  const sum = (hs: TrafficHour[]): TrafficHour => ({
    hourAt: hs[0]?.hourAt ?? now.toISOString(),
    requests: hs.reduce((a, h) => a + h.requests, 0),
    clientErrors: hs.reduce((a, h) => a + h.clientErrors, 0),
    serverErrors: hs.reduce((a, h) => a + h.serverErrors, 0),
  });
  const ago = (min: number) => new Date(now.getTime() - min * 60_000).toISOString();
  const later = (min: number) => new Date(now.getTime() + min * 60_000).toISOString();
  return {
    at: now.toISOString(),
    warnings: ["JOB_FAILED"],
    server: {
      jvm: {
        startedAt: ago(60 * 30),
        uptimeSeconds: 60 * 60 * 30,
        javaVersion: "25.0.1+8-LTS",
        cpus: 2,
        cpu: 0.12,
        processCpu: 0.06,
        memoryTotal: 1536 * 1024 * 1024,
        memoryFree: 420 * 1024 * 1024,
        heapUsed: 380 * MB,
        heapAfterGc: 210 * MB,
        heapMax: 1150 * MB,
        threads: 48,
      },
      disk: { path: "/", totalBytes: 80 * GB, freeBytes: 61 * GB },
    },
    db: {
      sizeBytes: 182 * MB,
      tables: [
        { name: "audit_log", bytes: 38 * MB, rows: 52000 },
        { name: "notifications", bytes: 31 * MB, rows: 64000 },
        { name: "site_pageviews", bytes: 22 * MB, rows: 120000 },
        { name: "notification_deliveries", bytes: 14 * MB, rows: 21000 },
        { name: "traffic_route_hourly", bytes: 9 * MB, rows: 30000 },
        { name: "postings", bytes: 6 * MB, rows: 900 },
        { name: "applications", bytes: 4 * MB, rows: 2100 },
        { name: "player_profiles", bytes: 3 * MB, rows: 1500 },
        { name: "uploads", bytes: 2 * MB, rows: 3400 },
        { name: "users", bytes: 2 * MB, rows: 1800 },
      ],
      connections: { active: 1, idle: 9, total: 10, max: 100 },
      pool: { active: 0, idle: 10, total: 10, max: 10, waiting: 0 },
      longQueries: [],
      cacheHitRatio: 0.998,
    },
    traffic: {
      days,
      hours,
      total: sum(hours),
      last24h: sum(hours.slice(-24)),
      slowRoutes: [
        { method: "GET", route: "/api/admin/server-status", requests: 12, serverErrors: 0, avgMs: 240, maxMs: 410 },
        { method: "POST", route: "/api/uploads", requests: 85, serverErrors: 0, avgMs: 190, maxMs: 1200 },
        { method: "GET", route: "/api/postings", requests: 2400, serverErrors: 1, avgMs: 48, maxMs: 380 },
        { method: "GET", route: "/api/players", requests: 1300, serverErrors: 0, avgMs: 41, maxMs: 290 },
        { method: "GET", route: "/api/postings/{id}", requests: 1900, serverErrors: 0, avgMs: 22, maxMs: 150 },
      ],
      busyRoutes: [
        { method: "POST", route: "/api/visits", requests: 5200, serverErrors: 0, avgMs: 6, maxMs: 80 },
        { method: "GET", route: "/api/postings", requests: 2400, serverErrors: 1, avgMs: 48, maxMs: 380 },
        { method: "GET", route: "/api/postings/{id}", requests: 1900, serverErrors: 0, avgMs: 22, maxMs: 150 },
        { method: "GET", route: "/api/auth/me", requests: 1700, serverErrors: 0, avgMs: 9, maxMs: 60 },
        { method: "GET", route: "/api/players", requests: 1300, serverErrors: 0, avgMs: 41, maxMs: 290 },
      ],
    },
    jobs: [
      { id: "BoardJob.run", lock: "board", lastStartAt: ago(3), status: "OK", error: null, nextAt: later(2) },
      { id: "CharacterSyncJob.run", lock: "character-sync", lastStartAt: ago(60 * 9), status: "FAILED", error: "HttpServerErrorException: 503 Service Unavailable", nextAt: later(60 * 15) },
      { id: "DeliveryJob.run", lock: null, lastStartAt: ago(0), status: "OK", error: null, nextAt: later(1) },
      { id: "TrafficJob.flush", lock: null, lastStartAt: ago(22), status: "OK", error: null, nextAt: later(38) },
      { id: "UnusedUploadPurgeJob.run", lock: "unused-upload-purge", lastStartAt: ago(60 * 20), status: null, error: null, nextAt: later(60 * 4) },
      { id: "UsageFetcher.fetch", lock: "usage-fetch", lastStartAt: ago(16), status: "OK", error: null, nextAt: later(44) },
    ],
    lightsail: {
      status: "OK",
      fetchedAt: ago(16),
      error: null,
      failedAt: null,
      instance: "lftall-api",
      quotaBytes: 4000 * GB,
      monthInBytes: 3 * GB,
      monthOutBytes: 11 * GB,
      since: now.toISOString().slice(0, 8) + "01",
    },
    r2: {
      status: "OK",
      fetchedAt: ago(16),
      error: null,
      failedAt: null,
      storageBytes: Math.round(1.4 * GB),
      objectCount: 3400,
      classA: 4200,
      classB: 96000,
      buckets: [
        { name: "lftall-public", bytes: Math.round(1.3 * GB), objects: 3300 },
        { name: "lftall-private", bytes: 100 * MB, objects: 100 },
      ],
      freeStorageBytes: 10 * GB,
      freeClassA: 1_000_000,
      freeClassB: 10_000_000,
    },
  };
}
