package com.lftall.ops;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 요청 수 세기 (#183). 모든 요청에서 메모리 숫자만 올리고, DB 에는 TrafficJob 이 1시간마다 한 번 씀.
 * 보안 필터보다 먼저 돌아서 404 · 401 도 셈. /actuator (배포 health 확인) · OPTIONS (CORS 사전 요청) 는 안 셈
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TrafficCounter extends OncePerRequestFilter {

	/** 주소 모양을 못 찾은 요청 (없는 주소 · 보안에서 막힘) */
	public static final String UNMATCHED = "UNMATCHED";

	/** 한 시간 · API 하나의 숫자 */
	static final class RouteStat {
		final LongAdder requests = new LongAdder();
		final LongAdder serverErrors = new LongAdder();
		final LongAdder totalMs = new LongAdder();
		final LongAccumulator maxMs = new LongAccumulator(Math::max, 0);
	}

	/** 한 시간의 숫자 */
	static final class HourStat {
		final LongAdder requests = new LongAdder();
		final LongAdder clientErrors = new LongAdder();
		final LongAdder serverErrors = new LongAdder();
		final Map<String, RouteStat> routes = new ConcurrentHashMap<>();
	}

	/** DB 에 쓸 한 줄 */
	public record RouteRow(String method, String route, long requests, long serverErrors, long totalMs, long maxMs) {
	}

	public record HourRow(Instant hourAt, long requests, long clientErrors, long serverErrors, List<RouteRow> routes) {
	}

	private final Map<Instant, HourStat> hours = new ConcurrentHashMap<>();
	/** 켜진 뒤 모든 요청 · 4xx 수 (요청 급증 알림 #235 이 10분마다 차이를 봄) */
	private final LongAdder total = new LongAdder();
	private final LongAdder totalClientErrors = new LongAdder();

	@Override
	protected boolean shouldNotFilter(HttpServletRequest req) {
		return "OPTIONS".equals(req.getMethod()) || req.getRequestURI().startsWith("/actuator");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws ServletException, IOException {
		long start = System.nanoTime();
		boolean failed = false;
		try {
			chain.doFilter(req, res);
		} catch (IOException | ServletException | RuntimeException e) {
			failed = true;
			throw e;
		} finally {
			Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
			int status = failed ? 500 : res.getStatus();
			record(Instant.now(), req.getMethod(), pattern == null ? UNMATCHED : pattern.toString(), status,
					(System.nanoTime() - start) / 1_000_000);
		}
	}

	/** 요청 하나 더하기 (테스트에서도 부름) */
	public void record(Instant at, String method, String route, int status, long ms) {
		HourStat h = hours.computeIfAbsent(at.truncatedTo(ChronoUnit.HOURS), k -> new HourStat());
		h.requests.increment();
		total.increment();
		if (status >= 500) {
			h.serverErrors.increment();
		} else if (status >= 400) {
			h.clientErrors.increment();
			totalClientErrors.increment();
		}
		RouteStat r = h.routes.computeIfAbsent(method + " " + route, k -> new RouteStat());
		r.requests.increment();
		if (status >= 500) {
			r.serverErrors.increment();
		}
		r.totalMs.add(ms);
		r.maxMs.accumulate(ms);
	}

	/** 켜진 뒤 요청 수 · 그중 4xx 수 */
	public long[] totals() {
		return new long[] { total.sum(), totalClientErrors.sum() };
	}

	/** before 보다 앞선 시간들을 꺼내고 메모리에서 지움 (before = null 이면 전부) */
	public List<HourRow> drain(Instant before) {
		List<HourRow> out = new ArrayList<>();
		for (Instant hour : List.copyOf(hours.keySet())) {
			if (before == null || hour.isBefore(before)) {
				HourStat h = hours.remove(hour);
				if (h != null) {
					out.add(toRow(hour, h));
				}
			}
		}
		return out;
	}

	/** 아직 DB 에 안 쓴 시간들 (화면에 지금 시간까지 보이게) — 지우지 않음 */
	public List<HourRow> pending() {
		List<HourRow> out = new ArrayList<>();
		hours.forEach((hour, h) -> out.add(toRow(hour, h)));
		return out;
	}

	private static HourRow toRow(Instant hour, HourStat h) {
		List<RouteRow> routes = new ArrayList<>();
		h.routes.forEach((key, r) -> {
			int sp = key.indexOf(' ');
			routes.add(new RouteRow(key.substring(0, sp), key.substring(sp + 1), r.requests.sum(),
					r.serverErrors.sum(), r.totalMs.sum(), r.maxMs.get()));
		});
		return new HourRow(hour, h.requests.sum(), h.clientErrors.sum(), h.serverErrors.sum(), routes);
	}

}
