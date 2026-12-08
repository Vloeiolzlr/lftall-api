"use client";

// 관리자 「서버 상태」 (#169, 서버 lftall-api #183) — 서버 · DB · 요청 수 · 예약 작업 · Lightsail/R2 사용량을 한눈에.
// 기준을 넘은 항목은 빨간색 (알림은 안 보냄). 1분마다 저절로 새로고침
import { ReactNode, useCallback, useEffect, useState } from "react";
import { getServerStatus } from "@/lib/api";
import { adminTime } from "@/lib/admin";
import {
  bytes,
  JOB_NAME,
  LIGHTSAIL_CONSOLE,
  R2_CONSOLE,
  ratio,
  ratioText,
  RouteStat,
  ServerStatus,
  TrafficHour,
  UsageStatus,
  uptime,
  WARNING_TEXT,
} from "@/lib/admin-server-status";

type Days = 1 | 7 | 30;
const DAYS: [Days, string][] = [
  [1, "24시간"],
  [7, "7일"],
  [30, "30일"],
];

const fmt = (n: number | null | undefined) => (n === null || n === undefined ? "-" : n.toLocaleString("ko-KR"));

function Chips<T extends string | number>({ label, value, items, onPick }: { label: string; value: T; items: [T, string][]; onPick: (v: T) => void }) {
  return (
    <div className="flex flex-wrap gap-2" role="group" aria-label={label}>
      {items.map(([v, text]) => (
        <button
          key={String(v)}
          type="button"
          aria-pressed={value === v}
          onClick={() => onPick(v)}
          className={`inline-flex h-9 items-center rounded-control border px-3 text-[15px] font-semibold transition-[border-color,background-color,color] duration-200 ease-lfall ${
            value === v ? "border-accent-fill bg-accent-soft text-accent" : "border-hair bg-bg text-ink hover:border-accent-fill"
          }`}
        >
          {text}
        </button>
      ))}
    </div>
  );
}

function Card({ title, hint, right, children }: { title: string; hint?: ReactNode; right?: ReactNode; children: ReactNode }) {
  return (
    <section className="min-w-0 rounded-card border border-hair bg-surface p-4">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 className="m-0 text-[17px] font-bold text-ink">{title}</h2>
        {right}
      </div>
      {hint && <p className="m-0 mt-1 text-[14px] text-dim">{hint}</p>}
      <div className="mt-3">{children}</div>
    </section>
  );
}

/** 사용량 한 줄: 이름 · 값 / 한도 · 막대 (warnAt 넘으면 빨간색) */
function Meter({ label, used, of, text, warnAt }: { label: string; used: number | null; of: number | null; text: string; warnAt: number }) {
  const r = used === null ? null : ratio(used, of);
  const hot = r !== null && r >= warnAt;
  const w = r === null ? 0 : Math.min(100, Math.max(1, Math.round(r * 100)));
  return (
    <div className="grid gap-1">
      <div className="flex items-baseline justify-between gap-3 text-[15px]">
        <span className="font-semibold text-ink">{label}</span>
        <span className={`tabular ${hot ? "font-bold text-danger" : "text-ink"}`}>
          {text}
          {r !== null && <span className="ml-2 text-[13px] text-dim">{ratioText(r)}</span>}
        </span>
      </div>
      <span className="block h-2 w-full overflow-hidden rounded-full bg-bg" aria-hidden>
        <span className={`block h-full rounded-full ${hot ? "bg-danger" : "bg-accent-fill"}`} style={{ width: `${w}%` }} />
      </span>
    </div>
  );
}

function Row({ label, value, hot }: { label: string; value: ReactNode; hot?: boolean }) {
  return (
    <div className="flex items-baseline justify-between gap-3 border-t border-hair py-2 text-[15px] first:border-t-0">
      <span className="text-dim">{label}</span>
      <span className={`tabular text-right ${hot ? "font-bold text-danger" : "text-ink"}`}>{value}</span>
    </div>
  );
}

/** 바깥 사용량 상태 글자 */
function UsageBadge({ status, fetchedAt }: { status: UsageStatus; fetchedAt: string | null }) {
  const text =
    status === "NOT_CONFIGURED" ? "키 없음" : status === "PENDING" ? "가져오는 중 (매시 7분)" : status === "ERROR" ? "가져오기 실패" : `${adminTime(fetchedAt)} 기준`;
  return <span className={`text-[13px] ${status === "ERROR" ? "font-bold text-danger" : "text-dim"}`}>{text}</span>;
}

/** 시간별 요청 막대 (정상 · 4xx · 5xx 쌓기). 대시보드 추이처럼 마우스 · 손가락을 올리면 그 시간 숫자 (기본은 지금 시간) */
function TrafficChart({ hours }: { hours: TrafficHour[] }) {
  const [hover, setHover] = useState<number | null>(null);
  const n = hours.length;
  const max = Math.max(1, ...hours.map((h) => h.requests));
  const idx = hover === null || hover >= n ? n - 1 : hover;
  const cur = hours[idx];
  const pick = (clientX: number, el: HTMLDivElement) => {
    const r = el.getBoundingClientRect();
    setHover(Math.min(n - 1, Math.max(0, Math.floor(((clientX - r.left) / r.width) * n))));
  };
  const pctOf = (v: number) => (v / max) * 100;
  const left = ((idx + 0.5) / n) * 100;
  const d = cur ? new Date(cur.hourAt) : null;
  // 아래 날짜 글자: 24시간 = 6시간마다, 7일 = 하루마다, 30일 = 5일마다 (한국 자정 기준)
  const every = n <= 24 ? 6 : n <= 168 ? 24 : 120;
  return (
    <div>
      <div
        className="relative mt-2 flex h-[180px] cursor-crosshair touch-none items-end border-b border-hair"
        onMouseMove={(e) => pick(e.clientX, e.currentTarget)}
        onMouseLeave={() => setHover(null)}
        onTouchStart={(e) => pick(e.touches[0].clientX, e.currentTarget)}
        onTouchMove={(e) => pick(e.touches[0].clientX, e.currentTarget)}
        role="img"
        aria-label={`시간별 요청 수, 최대 ${fmt(max)}건`}
      >
        {hours.map((h, i) => {
          const ok = Math.max(0, h.requests - h.clientErrors - h.serverErrors);
          const hot = i === idx;
          return (
            <div key={h.hourAt} className={`flex h-full flex-1 flex-col justify-end ${n <= 48 ? "px-[2px]" : n <= 200 ? "px-[0.5px]" : ""}`}>
              <div style={{ height: `${pctOf(h.serverErrors)}%` }} className="bg-danger" />
              <div style={{ height: `${pctOf(h.clientErrors)}%`, background: "var(--text-dim)", opacity: hot ? 1 : 0.6 }} />
              <div
                style={{
                  height: `${pctOf(ok)}%`,
                  background: hot ? "var(--accent-fill)" : "color-mix(in srgb, var(--accent-fill) 45%, var(--surface-2))",
                }}
              />
            </div>
          );
        })}
        {cur && (
          <>
            <span aria-hidden className="pointer-events-none absolute bottom-0 top-0 w-px bg-[var(--text-dim)] opacity-40" style={{ left: `${left}%` }} />
            <span
              className="tabular pointer-events-none absolute top-0 z-[2] grid gap-px whitespace-nowrap rounded-control border border-hair bg-bg px-2.5 py-1.5 shadow-[0_8px_20px_rgba(16,16,16,.12)]"
              style={{ left: `${left}%`, translate: `${left < 15 ? "-10%" : left > 85 ? "-90%" : "-50%"} 0` }}
            >
              <span className="text-[13px] text-dim">
                {d && `${d.getMonth() + 1}월 ${d.getDate()}일 ${String(d.getHours()).padStart(2, "0")}시`}
                {idx === n - 1 ? " · 지금" : ""}
              </span>
              <span className="text-[15px] font-extrabold text-ink">요청 {fmt(cur.requests)}건</span>
              <span className="text-[13px] text-dim">
                4xx {fmt(cur.clientErrors)} · <span className={cur.serverErrors > 0 ? "font-bold text-danger" : ""}>5xx {fmt(cur.serverErrors)}</span>
              </span>
            </span>
          </>
        )}
      </div>
      <div className="relative mt-1 h-5 text-[13px] text-dim">
        {hours.map((h, i) => {
          const t = new Date(h.hourAt);
          if ((n - 1 - i) % every !== 0) return null;
          const l = ((i + 0.5) / n) * 100;
          return (
            <span key={h.hourAt} className="tabular absolute -translate-x-1/2 whitespace-nowrap" style={{ left: `${Math.min(96, Math.max(4, l))}%` }}>
              {n <= 24 ? `${String(t.getHours()).padStart(2, "0")}시` : `${t.getMonth() + 1}.${t.getDate()}`}
            </span>
          );
        })}
      </div>
      <div className="mt-2 flex flex-wrap gap-4 text-[13px] text-dim">
        <span className="inline-flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-accent-fill" />
          정상
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-[var(--text-dim)]" />
          4xx (없는 주소 · 권한 없음 등)
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-danger" />
          5xx (서버 에러)
        </span>
      </div>
    </div>
  );
}

function RouteTable({ rows, empty }: { rows: RouteStat[]; empty: string }) {
  if (rows.length === 0) return <p className="m-0 text-[15px] text-dim">{empty}</p>;
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[440px] border-collapse text-[15px]">
        <thead>
          <tr className="text-left text-[13px] text-dim">
            <th className="py-2 pr-3 font-semibold">API</th>
            <th className="py-2 pl-3 text-right font-semibold">요청</th>
            <th className="py-2 pl-3 text-right font-semibold">평균</th>
            <th className="py-2 pl-3 text-right font-semibold">최대</th>
            <th className="py-2 pl-3 text-right font-semibold">5xx</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={`${r.method} ${r.route}`} className="border-t border-hair">
              <td className="py-2 pr-3">
                <span className="mr-1.5 text-[13px] font-bold text-dim">{r.method}</span>
                <span className="break-all text-ink">{r.route === "UNMATCHED" ? "없는 주소 · 막힌 요청" : r.route}</span>
              </td>
              <td className="tabular py-2 pl-3 text-right text-ink">{fmt(r.requests)}</td>
              <td className="tabular py-2 pl-3 text-right text-ink">{fmt(r.avgMs)}ms</td>
              <td className="tabular py-2 pl-3 text-right text-ink">{fmt(r.maxMs)}ms</td>
              <td className={`tabular py-2 pl-3 text-right ${r.serverErrors > 0 ? "font-bold text-danger" : "text-ink"}`}>{fmt(r.serverErrors)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function ServerStatusBoard() {
  const [days, setDays] = useState<Days>(7);
  const [data, setData] = useState<ServerStatus | null>(null);
  const [error, setError] = useState(false);
  const [loading, setLoading] = useState(false);

  const load = useCallback(
    (d: Days) => {
      setLoading(true);
      return getServerStatus(null, d)
        .then((s) => {
          setData(s);
          setError(false);
        })
        .catch(() => setError(true))
        .finally(() => setLoading(false));
    },
    [],
  );

  useEffect(() => {
    load(days);
    const t = setInterval(() => load(days), 60_000);
    return () => clearInterval(t);
  }, [days, load]);

  if (!data) {
    return error ? (
      <p className="m-0 text-[15px] text-danger">불러오지 못했어요. 새로고침해 주세요.</p>
    ) : (
      <p className="m-0 text-[15px] text-dim">불러오는 중…</p>
    );
  }

  const { jvm, disk } = data.server;
  const { db, traffic, lightsail: ls, r2 } = data;
  const w = new Set(data.warnings);
  const diskUsed = disk.totalBytes - disk.freeBytes;
  const errRate = ratio(traffic.last24h.serverErrors, traffic.last24h.requests);

  return (
    <div className="grid gap-4">
      {/* 경고 줄 */}
      <section
        className={`rounded-card border p-4 ${data.warnings.length ? "border-danger bg-danger-soft" : "border-hair bg-surface"}`}
        aria-live="polite"
      >
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h2 className={`m-0 text-[17px] font-bold ${data.warnings.length ? "text-danger" : "text-ink"}`}>
            {data.warnings.length ? `확인할 것 ${data.warnings.length}개` : "이상 없음"}
          </h2>
          <div className="flex items-center gap-3">
            <span className="text-[13px] text-dim">{adminTime(data.at)} 기준 · 1분마다 새로고침</span>
            <button
              type="button"
              onClick={() => load(days)}
              disabled={loading}
              className="inline-flex h-9 items-center rounded-control border border-hair bg-bg px-3 text-[15px] font-semibold text-ink transition-colors duration-200 ease-lfall hover:border-accent-fill disabled:opacity-60"
            >
              {loading ? "불러오는 중…" : "새로고침"}
            </button>
          </div>
        </div>
        {data.warnings.length > 0 && (
          <ul className="m-0 mt-2 grid list-disc gap-1 pl-5 text-[15px] text-danger">
            {data.warnings.map((c) => (
              <li key={c}>{WARNING_TEXT[c] ?? c}</li>
            ))}
          </ul>
        )}
        {error && <p className="m-0 mt-2 text-[14px] text-danger">방금 새로고침은 실패했어요. 위 값은 그 전 것이에요.</p>}
      </section>

      <div className="grid gap-4 lg:grid-cols-2">
        <Card title="서버" hint={`켜진 지 ${uptime(jvm.uptimeSeconds)} (${adminTime(jvm.startedAt)} 배포) · Java ${jvm.javaVersion} · CPU ${jvm.cpus}개`}>
          <div className="grid gap-3">
            <Meter label="디스크" used={diskUsed} of={disk.totalBytes} text={`${bytes(diskUsed)} / ${bytes(disk.totalBytes)}`} warnAt={0.8} />
            <Meter
              label="앱 메모리 (힙, GC 뒤)"
              used={jvm.heapAfterGc}
              of={jvm.heapMax}
              text={`${bytes(jvm.heapAfterGc)} / ${bytes(jvm.heapMax)}`}
              warnAt={0.85}
            />
            <Meter
              label="컨테이너 메모리"
              used={jvm.memoryTotal - jvm.memoryFree}
              of={jvm.memoryTotal}
              text={`${bytes(jvm.memoryTotal - jvm.memoryFree)} / ${bytes(jvm.memoryTotal)}`}
              warnAt={0.9}
            />
          </div>
          <div className="mt-3">
            <Row label="CPU (서버 전체 · 이 앱)" value={`${ratioText(jvm.cpu)} · ${ratioText(jvm.processCpu)}`} />
            <Row label="힙 지금 (GC 전 포함)" value={bytes(jvm.heapUsed)} />
            <Row label="스레드" value={fmt(jvm.threads)} />
          </div>
        </Card>

        <Card title="DB" hint={`전체 ${bytes(db.sizeBytes)} · 캐시 적중률 ${ratioText(db.cacheHitRatio)}`}>
          <Row label="DB 연결 (사용 중 · 대기 · 전체 / 한도)" value={`${db.connections.active} · ${db.connections.idle} · ${db.connections.total} / ${db.connections.max}`} hot={w.has("DB_CONNECTIONS_HIGH")} />
          <Row
            label="앱 연결 풀 (사용 중 / 최대 · 기다림)"
            value={db.pool ? `${db.pool.active} / ${db.pool.max} · ${db.pool.waiting}` : "-"}
            hot={w.has("POOL_WAITING")}
          />
          <Row label="5초 넘게 도는 쿼리" value={`${db.longQueries.length}개`} hot={db.longQueries.length > 0} />
          {db.longQueries.length > 0 && (
            <ul className="m-0 mb-2 grid list-none gap-1 p-0">
              {db.longQueries.map((q) => (
                <li key={q.pid} className="rounded-control bg-danger-soft px-2 py-1 text-[13px] text-danger">
                  <span className="font-bold">{q.seconds}초</span> · {q.query}
                </li>
              ))}
            </ul>
          )}
          <h3 className="m-0 mt-3 text-[15px] font-bold text-ink">큰 표 10개</h3>
          <div className="mt-1 overflow-x-auto">
            <table className="w-full min-w-[320px] border-collapse text-[15px]">
              <tbody>
                {db.tables.map((t) => (
                  <tr key={t.name} className="border-t border-hair first:border-t-0">
                    <td className="break-all py-1.5 pr-3 text-ink">{t.name}</td>
                    <td className="tabular py-1.5 pl-3 text-right text-dim">약 {fmt(Math.round(t.rows))}줄</td>
                    <td className="tabular py-1.5 pl-3 text-right text-ink">{bytes(t.bytes)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Card>
      </div>

      <Card
        title="요청"
        hint={
          <>
            최근 24시간 {fmt(traffic.last24h.requests)}건 · 4xx {fmt(traffic.last24h.clientErrors)} · 5xx{" "}
            <span className={w.has("ERROR_RATE_HIGH") ? "font-bold text-danger" : ""}>
              {fmt(traffic.last24h.serverErrors)} ({ratioText(errRate)})
            </span>
            {" "}· 기간 합계 {fmt(traffic.total.requests)}건
          </>
        }
        right={<Chips label="기간" value={days} items={DAYS} onPick={setDays} />}
      >
        <TrafficChart hours={traffic.hours} />
      </Card>

      <div className="grid gap-4 lg:grid-cols-2">
        <Card title="느린 API" hint="평균 응답 시간 순 (5번 넘게 불린 것만)">
          <RouteTable rows={traffic.slowRoutes} empty="아직 기록이 없어요." />
        </Card>
        <Card title="많이 불린 API" hint="이 기간 요청 수 순">
          <RouteTable rows={traffic.busyRoutes} empty="아직 기록이 없어요." />
        </Card>
      </div>

      <Card title="예약 작업" hint="결과는 서버가 켜진 뒤(마지막 배포 뒤) 것만 보여요. 마지막 실행은 그 전 기록도 포함해요.">
        <div className="overflow-x-auto">
          <table className="w-full min-w-[560px] border-collapse text-[15px]">
            <thead>
              <tr className="text-left text-[13px] text-dim">
                <th className="py-2 pr-3 font-semibold">작업</th>
                <th className="py-2 pl-3 font-semibold">결과</th>
                <th className="py-2 pl-3 text-right font-semibold">마지막 실행</th>
                <th className="py-2 pl-3 text-right font-semibold">다음 실행</th>
              </tr>
            </thead>
            <tbody>
              {data.jobs.map((j) => (
                <tr key={j.id} className="border-t border-hair align-top">
                  <td className="py-2 pr-3">
                    <span className="block font-semibold text-ink">{JOB_NAME[j.id] ?? j.id}</span>
                    <span className="block text-[13px] text-dim">{j.id}</span>
                  </td>
                  <td className="py-2 pl-3">
                    {j.status === "FAILED" ? (
                      <span className="font-bold text-danger">실패</span>
                    ) : j.status === "OK" ? (
                      <span className="text-ink">성공</span>
                    ) : j.status === "RUNNING" ? (
                      <span className="text-accent">도는 중</span>
                    ) : (
                      <span className="text-dim">켜진 뒤 아직 안 돎</span>
                    )}
                    {j.error && <span className="mt-0.5 block break-all text-[13px] text-danger">{j.error}</span>}
                  </td>
                  <td className="tabular py-2 pl-3 text-right text-ink">{adminTime(j.lastStartAt)}</td>
                  <td className="tabular py-2 pl-3 text-right text-ink">{adminTime(j.nextAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>

      <div className="grid gap-4 lg:grid-cols-2">
        <Card
          title="Lightsail 전송량"
          right={<UsageBadge status={ls.status} fetchedAt={ls.fetchedAt} />}
          hint={
            <>
              이번 달 (UTC) 들어오고 나간 합계{ls.since && ls.since.slice(8) !== "01" ? ` · ${ls.since}부터 기록` : ""} ·{" "}
              <a href={LIGHTSAIL_CONSOLE} target="_blank" rel="noreferrer" className="font-semibold text-accent">
                콘솔 열기 →
              </a>
            </>
          }
        >
          {ls.status === "NOT_CONFIGURED" ? (
            <p className="m-0 text-[15px] text-dim">서버 .env.prod 에 LIGHTSAIL_ACCESS_KEY · LIGHTSAIL_SECRET_KEY 가 없어요.</p>
          ) : (
            <div className="grid gap-3">
              <Meter
                label="전송량"
                used={ls.monthInBytes + ls.monthOutBytes}
                of={ls.quotaBytes}
                text={`${bytes(ls.monthInBytes + ls.monthOutBytes)} / ${bytes(ls.quotaBytes)}`}
                warnAt={0.8}
              />
              <div>
                <Row label="들어옴 · 나감" value={`${bytes(ls.monthInBytes)} · ${bytes(ls.monthOutBytes)}`} />
              </div>
            </div>
          )}
          {ls.status === "ERROR" && <p className="m-0 mt-2 break-all text-[13px] text-danger">{adminTime(ls.failedAt)} 실패: {ls.error}</p>}
        </Card>

        <Card
          title="R2 파일 저장소"
          right={<UsageBadge status={r2.status} fetchedAt={r2.fetchedAt} />}
          hint={
            <>
              무료 한도 대비 · 요청 수는 이번 달 (UTC) ·{" "}
              <a href={R2_CONSOLE} target="_blank" rel="noreferrer" className="font-semibold text-accent">
                콘솔 열기 →
              </a>
            </>
          }
        >
          {r2.status === "NOT_CONFIGURED" ? (
            <p className="m-0 text-[15px] text-dim">서버 .env.prod 에 CLOUDFLARE_ACCOUNT_ID · CLOUDFLARE_API_TOKEN 이 없어요.</p>
          ) : (
            <div className="grid gap-3">
              <Meter label="저장 용량" used={r2.storageBytes} of={r2.freeStorageBytes} text={`${bytes(r2.storageBytes)} / ${bytes(r2.freeStorageBytes)}`} warnAt={0.8} />
              <Meter label="쓰기 요청 (Class A)" used={r2.classA} of={r2.freeClassA} text={`${fmt(r2.classA)} / ${fmt(r2.freeClassA)}`} warnAt={0.8} />
              <Meter label="읽기 요청 (Class B)" used={r2.classB} of={r2.freeClassB} text={`${fmt(r2.classB)} / ${fmt(r2.freeClassB)}`} warnAt={0.8} />
              <div>
                {r2.buckets.map((b) => (
                  <Row key={b.name} label={b.name} value={`${bytes(b.bytes)} · 파일 ${fmt(b.objects)}개`} />
                ))}
              </div>
            </div>
          )}
          {r2.status === "ERROR" && <p className="m-0 mt-2 break-all text-[13px] text-danger">{adminTime(r2.failedAt)} 실패: {r2.error}</p>}
        </Card>
      </div>
    </div>
  );
}
