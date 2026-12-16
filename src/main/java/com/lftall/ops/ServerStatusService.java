package com.lftall.ops;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.lftall.ops.ServerStatusDtos.Db;
import com.lftall.ops.ServerStatusDtos.LightsailUsage;
import com.lftall.ops.ServerStatusDtos.R2Usage;
import com.lftall.ops.ServerStatusDtos.RouteStat;
import com.lftall.ops.ServerStatusDtos.Server;
import com.lftall.ops.ServerStatusDtos.ServerStatus;
import com.lftall.ops.ServerStatusDtos.Traffic;
import com.lftall.ops.SystemProbe.Disk;
import com.lftall.ops.SystemProbe.Job;
import com.lftall.ops.SystemProbe.Jvm;
import com.lftall.ops.SystemProbe.Pool;
import com.lftall.ops.TrafficCounter.HourRow;
import com.lftall.ops.TrafficCounter.RouteRow;
import com.lftall.ops.TrafficRepository.Hour;
import com.lftall.ops.TrafficRepository.Route;
import com.lftall.ops.UsageFetcher.LightsailData;
import com.lftall.ops.UsageFetcher.R2Data;
import com.lftall.ops.UsageRepository.Snapshot;
import com.lftall.ops.UsageRepository.Transfer;
import com.lftall.translate.TranslationService;
import com.lftall.translate.TranslationService.Overview;

import tools.jackson.databind.json.JsonMapper;

/** 관리자 서버 상태 (#183) — 부를 때마다 지금 값을 모음 (요청 수 그래프 · 바깥 사용량만 DB 에 쌓인 값) */
@Service
public class ServerStatusService {

	// 경고 기준 (2026-12-09 결정: 화면 빨간 표시만)
	static final double DISK_WARN = 0.80;
	static final double HEAP_WARN = 0.85;
	static final double DB_CONN_WARN = 0.80;
	static final double ERROR_RATE_WARN = 0.01;
	static final long ERROR_RATE_MIN_REQUESTS = 100;
	static final double USAGE_WARN = 0.80;
	static final int LONG_QUERY_SECONDS = 5;

	// R2 무료 한도 (한 달)
	static final long R2_FREE_STORAGE = 10_000_000_000L;
	static final long R2_FREE_CLASS_A = 1_000_000L;
	static final long R2_FREE_CLASS_B = 10_000_000L;

	private final SystemProbe probe;
	private final DbStatsRepository db;
	private final TrafficRepository traffic;
	private final TrafficCounter counter;
	private final UsageRepository usage;
	private final UsageFetcher fetcher;
	private final JsonMapper json;
	private final TranslationService translations;

	public ServerStatusService(SystemProbe probe, DbStatsRepository db, TrafficRepository traffic,
			TrafficCounter counter, UsageRepository usage, UsageFetcher fetcher, JsonMapper json,
			TranslationService translations) {
		this.probe = probe;
		this.db = db;
		this.traffic = traffic;
		this.counter = counter;
		this.usage = usage;
		this.fetcher = fetcher;
		this.json = json;
		this.translations = translations;
	}

	/** days = 요청 그래프 기간 (1~30, 기본 7) */
	public ServerStatus status(Integer days) {
		int d = days == null ? 7 : Math.max(1, Math.min(30, days));
		Instant now = Instant.now();

		Jvm jvm = probe.jvm();
		Disk disk = probe.disk();
		Pool pool = probe.pool();
		Db dbStat = new Db(db.databaseBytes(), db.largestTables(10), db.connections(), pool,
				db.longQueries(LONG_QUERY_SECONDS), db.cacheHitRatio());
		Traffic t = traffic(d, now);
		List<Job> jobs = probe.jobs();
		LightsailUsage ls = lightsail();
		R2Usage r2 = r2();
		Overview tr = translations.overview();

		List<String> w = new ArrayList<>();
		if (disk.totalBytes() > 0 && 1.0 - (double) disk.freeBytes() / disk.totalBytes() >= DISK_WARN) {
			w.add("DISK_HIGH");
		}
		if (jvm.heapMax() > 0 && (double) jvm.heapAfterGc() / jvm.heapMax() >= HEAP_WARN) {
			w.add("HEAP_HIGH");
		}
		if (dbStat.connections().max() > 0
				&& (double) dbStat.connections().total() / dbStat.connections().max() >= DB_CONN_WARN) {
			w.add("DB_CONNECTIONS_HIGH");
		}
		if (pool != null && pool.waiting() > 0) {
			w.add("POOL_WAITING");
		}
		if (!dbStat.longQueries().isEmpty()) {
			w.add("LONG_QUERY");
		}
		if (jobs.stream().anyMatch(j -> "FAILED".equals(j.status()))) {
			w.add("JOB_FAILED");
		}
		Hour day = t.last24h();
		if (day.requests() >= ERROR_RATE_MIN_REQUESTS
				&& (double) day.serverErrors() / day.requests() >= ERROR_RATE_WARN) {
			w.add("ERROR_RATE_HIGH");
		}
		if (ls.quotaBytes() != null && ls.quotaBytes() > 0
				&& (double) (ls.monthInBytes() + ls.monthOutBytes()) / ls.quotaBytes() >= USAGE_WARN) {
			w.add("LIGHTSAIL_TRANSFER_HIGH");
		}
		if (over(r2.storageBytes(), R2_FREE_STORAGE)) {
			w.add("R2_STORAGE_HIGH");
		}
		if (over(r2.classA(), R2_FREE_CLASS_A)) {
			w.add("R2_CLASS_A_HIGH");
		}
		if (over(r2.classB(), R2_FREE_CLASS_B)) {
			w.add("R2_CLASS_B_HIGH");
		}
		if ("ERROR".equals(ls.status()) || "ERROR".equals(r2.status())) {
			w.add("USAGE_FETCH_FAILED");
		}
		if ("CAPPED".equals(tr.status())) {
			w.add("TRANSLATE_CAPPED");
		}
		return new ServerStatus(now, w, new Server(jvm, disk), dbStat, t, jobs, ls, r2, tr);
	}

	/** DB 에 쌓인 시간별 줄 + 아직 메모리에 있는 줄을 합쳐서 빈 시간은 0 으로 */
	Traffic traffic(int days, Instant now) {
		Instant current = now.truncatedTo(ChronoUnit.HOURS);
		Instant from = current.minus(days * 24L - 1, ChronoUnit.HOURS);
		Map<Instant, long[]> byHour = new LinkedHashMap<>();
		for (Instant h = from; !h.isAfter(current); h = h.plus(1, ChronoUnit.HOURS)) {
			byHour.put(h, new long[3]);
		}
		Map<String, long[]> routes = new LinkedHashMap<>(); // requests, serverErrors, totalMs, maxMs
		for (Hour h : traffic.hours(from)) {
			add(byHour, h.hourAt(), h.requests(), h.clientErrors(), h.serverErrors());
		}
		for (Route r : traffic.routes(from)) {
			addRoute(routes, r.method(), r.route(), r.requests(), r.serverErrors(), r.totalMs(), r.maxMs());
		}
		for (HourRow h : counter.pending()) {
			if (!h.hourAt().isBefore(from)) {
				add(byHour, h.hourAt(), h.requests(), h.clientErrors(), h.serverErrors());
				for (RouteRow r : h.routes()) {
					addRoute(routes, r.method(), r.route(), r.requests(), r.serverErrors(), r.totalMs(), r.maxMs());
				}
			}
		}
		List<Hour> hours = new ArrayList<>();
		long[] total = new long[3], last24 = new long[3];
		Instant dayFrom = current.minus(23, ChronoUnit.HOURS);
		byHour.forEach((h, v) -> {
			hours.add(new Hour(h, v[0], v[1], v[2]));
			for (int i = 0; i < 3; i++) {
				total[i] += v[i];
				if (!h.isBefore(dayFrom)) {
					last24[i] += v[i];
				}
			}
		});
		List<RouteStat> stats = new ArrayList<>();
		routes.forEach((key, v) -> {
			int sp = key.indexOf(' ');
			stats.add(new RouteStat(key.substring(0, sp), key.substring(sp + 1), v[0], v[1],
					v[0] == 0 ? 0 : v[2] / v[0], v[3]));
		});
		List<RouteStat> slow = stats.stream()
				.filter(s -> !TrafficCounter.UNMATCHED.equals(s.route()) && s.requests() >= 5)
				.sorted(Comparator.comparingLong(RouteStat::avgMs).reversed()).limit(5).toList();
		List<RouteStat> busy = stats.stream()
				.sorted(Comparator.comparingLong(RouteStat::requests).reversed()).limit(5).toList();
		return new Traffic(days, hours, new Hour(from, total[0], total[1], total[2]),
				new Hour(dayFrom, last24[0], last24[1], last24[2]), slow, busy);
	}

	LightsailUsage lightsail() {
		LocalDate monthStart = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		Transfer tr = usage.transferSince(monthStart);
		Optional<Snapshot> s = usage.find(UsageFetcher.LIGHTSAIL);
		LightsailData data = s.map(Snapshot::data).map(j -> json.readValue(j, LightsailData.class)).orElse(null);
		return new LightsailUsage(status(s, fetcher.lightsailConfigured()), s.map(Snapshot::fetchedAt).orElse(null),
				s.map(Snapshot::error).orElse(null), s.map(Snapshot::failedAt).orElse(null),
				data == null ? null : data.instance(), data == null ? null : data.quotaBytes(), tr.inBytes(),
				tr.outBytes(), tr.firstDay());
	}

	R2Usage r2() {
		Optional<Snapshot> s = usage.find(UsageFetcher.R2);
		R2Data data = s.map(Snapshot::data).map(j -> json.readValue(j, R2Data.class)).orElse(null);
		return new R2Usage(status(s, fetcher.r2Configured()), s.map(Snapshot::fetchedAt).orElse(null),
				s.map(Snapshot::error).orElse(null), s.map(Snapshot::failedAt).orElse(null),
				data == null ? null : data.storageBytes(), data == null ? null : data.objectCount(),
				data == null ? null : data.classA(), data == null ? null : data.classB(),
				data == null ? List.of() : data.buckets(), R2_FREE_STORAGE, R2_FREE_CLASS_A, R2_FREE_CLASS_B);
	}

	/** 마지막 시도가 실패면 ERROR (예전 값은 그대로 보여줌) */
	private static String status(Optional<Snapshot> s, boolean configured) {
		if (s.isEmpty()) {
			return configured ? "PENDING" : "NOT_CONFIGURED";
		}
		Snapshot v = s.get();
		if (v.failedAt() != null && (v.fetchedAt() == null || v.failedAt().isAfter(v.fetchedAt()))) {
			return "ERROR";
		}
		return v.fetchedAt() == null ? (configured ? "PENDING" : "NOT_CONFIGURED") : "OK";
	}

	private static boolean over(Long used, long limit) {
		return used != null && (double) used / limit >= USAGE_WARN;
	}

	private static void add(Map<Instant, long[]> byHour, Instant h, long req, long c4, long c5) {
		long[] v = byHour.get(h);
		if (v != null) {
			v[0] += req;
			v[1] += c4;
			v[2] += c5;
		}
	}

	private static void addRoute(Map<String, long[]> routes, String method, String route, long req, long err,
			long totalMs, long maxMs) {
		long[] v = routes.computeIfAbsent(method + " " + route, k -> new long[4]);
		v[0] += req;
		v[1] += err;
		v[2] += totalMs;
		v[3] = Math.max(v[3], maxMs);
	}

}
