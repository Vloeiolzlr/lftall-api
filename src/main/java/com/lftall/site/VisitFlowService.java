package com.lftall.site;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.common.error.ApiException;

/**
 * 관리자 「방문 흐름」 집계 (#173). 원본 site_pageviews (90일) + 지난 날 합계 site_page_daily.
 * - 방문 = 같은 tab 에서 30분 안에 이어진 화면들. 30분 넘게 조용하면 새 방문
 * - 로그인 · 언어 거르기는 방문의 첫 화면 기준 (가입하면서 로그인돼도 비로그인 방문으로 셈)
 * - 화면 표(pages)는 원본 + 합계, 들어온 곳 · 퍼널은 원본(최근 90일)만 → rawFrom 으로 알려 줌
 * - 화면 열기가 하나도 없는 방문(LEAVE · 이벤트만)은 방문으로 안 셈
 * 세션 시간 · 사람 수 (#189): engagement 는 원본(rawFrom~to, 거르기 적용), months 는 최근 12개월 (거르기 없음)
 */
@Service
public class VisitFlowService {

	static final ZoneId OFFICE = VisitService.OFFICE;

	/** 원본을 남겨 두는 날 수 (VisitPurgeJob 이 이보다 오래된 원본을 합계로 옮김) */
	public static final int RAW_DAYS = 90;

	/** 한 번에 볼 수 있는 최대 기간 */
	static final int MAX_RANGE_DAYS = 400;

	static final int TOP_PAGES = 50;
	static final int TOP_REFERRERS = 20;

	/** 화면 한 줄. 이탈률 = exits / views 는 웹이 계산 */
	public record PageRow(String path, long views, long entries, long exits, long bounces) {
	}

	/** host = null 이면 바로 들어옴 (주소 입력 · 즐겨찾기 · 앱 안 링크 등) */
	public record RefRow(String host, long visits) {
	}

	/** 가입: 전체 방문 → 가입 화면(/signup, /signup/social)까지 온 방문 → 가입 완료한 방문 */
	public record SignupFunnel(long visits, long signupPage, long done) {
	}

	/** 지원: 공고 상세를 본 방문 → 지원 창을 연 방문 → 지원 완료한 방문 */
	public record ApplyFunnel(long postingPage, long opened, long done) {
	}

	/**
	 * 세션 시간 · 사람 수 (#189). 비율은 웹이 계산 (방문당 시간 = durationSec / visits, 사용자당 조회 = visitorViews / visitors,
	 * 사용자당 시간 = visitorDurationSec / visitors, 재방문률 = returning / visitors)
	 * @param visits             방문 수 (ID 없는 방문 포함)
	 * @param views              화면 열기 수
	 * @param durationSec        방문 시간 합 (초). 방문 시간 = 그 방문의 첫 기록 ~ 마지막 기록 (LEAVE 포함)
	 * @param visitors           순 방문자 (ID 있는 사람)
	 * @param returning          그중 기간 안 첫 방문일 전에 (최근 90일) 온 적 있는 사람
	 * @param visitorViews       ID 있는 방문의 화면 열기 수
	 * @param visitorDurationSec ID 있는 방문의 시간 합 (초)
	 */
	public record Engagement(long visits, long views, long durationSec, long visitors, long returning,
			long visitorViews, long visitorDurationSec) {
	}

	/** 한 달 숫자. month = 그 달 1일 (한국 날짜). 이번 달은 실시간 */
	public record MonthRow(LocalDate month, long visitors, long returning, long visits, long views,
			long durationSec) {
	}

	/** months 에 담는 달 수 (이번 달 포함) */
	static final int MONTHS = 12;

	/**
	 * @param from     시작 날짜 (한국 날짜, 포함)
	 * @param to       끝 날짜 (포함)
	 * @param rawFrom  들어온 곳 · 퍼널이 다루는 첫 날짜 (from 이 90일보다 오래되면 from 보다 늦음)
	 * @param visits   방문 수
	 * @param views    화면 열기 수
	 * @param bounces  화면 하나만 보고 나간 방문 수
	 * @param pages    화면 TOP 50 (views 많은 순)
	 * @param engagement 세션 시간 · 사람 수 (rawFrom~to)
	 * @param months   최근 12개월 (새 달부터, 거르기 없음, 기록 없는 달은 빠짐)
	 */
	public record VisitFlow(LocalDate from, LocalDate to, LocalDate rawFrom, long visits, long views, long bounces,
			List<PageRow> pages, List<RefRow> referrers, SignupFunnel signup, ApplyFunnel apply,
			Engagement engagement, List<MonthRow> months) {
	}

	private final JdbcTemplate jdbc;

	public VisitFlowService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** loggedIn · locale 이 null 이면 거르지 않음 */
	public VisitFlow flow(LocalDate from, LocalDate to, Boolean loggedIn, String locale) {
		LocalDate today = LocalDate.now(OFFICE);
		LocalDate f = from == null ? today.minusDays(6) : from;
		LocalDate t = to == null ? today : to;
		if (t.isBefore(f) || f.plusDays(MAX_RANGE_DAYS).isBefore(t)) {
			throw invalid("기간은 하루 이상, " + MAX_RANGE_DAYS + "일 이하로 골라 주세요");
		}
		if (locale != null && !locale.equals("ko") && !locale.equals("en")) {
			throw invalid("locale 은 ko · en 중 하나입니다");
		}
		LocalDate rawFrom = f.isBefore(today.minusDays(RAW_DAYS - 1)) ? today.minusDays(RAW_DAYS - 1) : f;

		Base base = base(f, t, loggedIn, locale);

		// 화면 표: 원본 + 지난 날 합계
		List<Object> pageArgs = new ArrayList<>(base.args());
		StringBuilder daily = new StringBuilder("""
				SELECT path, views::bigint, entries::bigint, exits::bigint, bounces::bigint
				FROM site_page_daily WHERE day >= ? AND day <= ?""");
		pageArgs.add(f);
		pageArgs.add(t);
		if (loggedIn != null) {
			daily.append(" AND logged_in = ?");
			pageArgs.add(loggedIn);
		}
		if (locale != null) {
			daily.append(" AND locale = ?");
			pageArgs.add(locale);
		}
		List<PageRow> all = jdbc.query(base.sql() + """
				, raw AS (
				    SELECT path, count(*) AS views,
				           count(*) FILTER (WHERE i = 1) AS entries,
				           count(*) FILTER (WHERE j = 1) AS exits,
				           count(*) FILTER (WHERE n = 1) AS bounces
				    FROM pv GROUP BY path)
				SELECT path, sum(views) AS views, sum(entries) AS entries, sum(exits) AS exits, sum(bounces) AS bounces
				FROM (SELECT * FROM raw UNION ALL """ + " " + daily + """
				) u GROUP BY path""",
				(rs, i) -> new PageRow(rs.getString("path"), rs.getLong("views"), rs.getLong("entries"),
						rs.getLong("exits"), rs.getLong("bounces")),
				pageArgs.toArray());
		long visits = all.stream().mapToLong(PageRow::entries).sum();
		long views = all.stream().mapToLong(PageRow::views).sum();
		long bounces = all.stream().mapToLong(PageRow::bounces).sum();
		List<PageRow> pages = all.stream()
				.sorted(Comparator.comparingLong(PageRow::views).reversed().thenComparing(PageRow::path))
				.limit(TOP_PAGES)
				.toList();

		// 들어온 곳 · 퍼널: 원본만
		Base raw = base(rawFrom, t, loggedIn, locale);
		List<RefRow> referrers = jdbc.query(raw.sql() + """
				SELECT v_ref AS host, count(*) AS visits FROM pv WHERE i = 1
				GROUP BY v_ref ORDER BY visits DESC, host NULLS FIRST LIMIT """ + " " + TOP_REFERRERS,
				(rs, i) -> new RefRow(rs.getString("host"), rs.getLong("visits")),
				raw.args().toArray());

		Object[] funnel = jdbc.queryForObject(raw.sql() + """
				, per AS (
				    SELECT tab, vn,
				           bool_or(event IS NULL AND (path = '/signup' OR path LIKE '/signup/%')) AS signup,
				           bool_or(event = 'SIGNUP_DONE') AS signup_done,
				           bool_or(event IS NULL AND path = '/postings/:id') AS posting,
				           bool_or(event = 'APPLY_OPEN') AS apply_open,
				           bool_or(event = 'APPLY_DONE') AS apply_done
				    FROM f GROUP BY tab, vn HAVING bool_or(event IS NULL))
				SELECT count(*) FILTER (WHERE true),
				       count(*) FILTER (WHERE signup),
				       count(*) FILTER (WHERE signup_done),
				       count(*) FILTER (WHERE posting),
				       count(*) FILTER (WHERE posting AND apply_open),
				       count(*) FILTER (WHERE posting AND apply_done)
				FROM per""",
				(rs, i) -> new Object[] { rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
						rs.getLong(6) },
				raw.args().toArray());

		return new VisitFlow(f, t, rawFrom, visits, views, bounces, pages, referrers,
				new SignupFunnel((long) funnel[0], (long) funnel[1], (long) funnel[2]),
				new ApplyFunnel((long) funnel[3], (long) funnel[4], (long) funnel[5]),
				engagement(raw), months(today));
	}

	/** 방문(v) → 사람(p) 으로 묶어 셈. 재방문 = 기간 안 첫 방문일(한국) 전에 원본 기록이 있는 사람 */
	private Engagement engagement(Base b) {
		return jdbc.queryForObject(b.sql() + """
				, v AS (
				    SELECT (array_agg(visitor ORDER BY at, seq) FILTER (WHERE visitor IS NOT NULL))[1] AS visitor,
				           count(*) FILTER (WHERE event IS NULL) AS views, min(at) AS t0,
				           extract(epoch FROM max(at) - min(at))::bigint AS sec
				    FROM f GROUP BY tab, vn HAVING bool_or(event IS NULL)),
				p AS (
				    SELECT visitor, min(t0) AS first_at, sum(views) AS views, sum(sec) AS sec
				    FROM v WHERE visitor IS NOT NULL GROUP BY visitor)
				SELECT (SELECT count(*) FROM v) AS visits,
				       (SELECT coalesce(sum(views), 0) FROM v) AS views,
				       (SELECT coalesce(sum(sec), 0) FROM v) AS sec,
				       count(*) AS visitors,
				       count(*) FILTER (WHERE EXISTS (
				           SELECT 1 FROM site_pageviews o WHERE o.visitor = p.visitor
				           AND o.at < (date_trunc('day', p.first_at AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul')
				       )) AS returners,
				       coalesce(sum(views), 0) AS visitor_views,
				       coalesce(sum(sec), 0) AS visitor_sec
				FROM p""",
				(rs, i) -> new Engagement(rs.getLong("visits"), rs.getLong("views"), rs.getLong("sec"),
						rs.getLong("visitors"), rs.getLong("returners"), rs.getLong("visitor_views"),
						rs.getLong("visitor_sec")),
				b.args().toArray());
	}

	/** 한 달 전체 (거르기 없음) */
	private MonthRow month(LocalDate first) {
		LocalDate last = first.plusMonths(1).minusDays(1);
		Engagement e = engagement(base(first, last, null, null));
		return new MonthRow(first, e.visitors(), e.returning(), e.visits(), e.views(), e.durationSec());
	}

	/** 이번 달은 실시간 + 지난 11개월은 저장된 숫자 */
	private List<MonthRow> months(LocalDate today) {
		LocalDate thisMonth = today.withDayOfMonth(1);
		List<MonthRow> out = new ArrayList<>();
		out.add(month(thisMonth));
		out.addAll(jdbc.query("""
				SELECT month, visitors, returners, visits, views, duration_sec FROM site_visitor_monthly
				WHERE month >= ? AND month < ? ORDER BY month DESC""",
				(rs, i) -> new MonthRow(rs.getObject("month", LocalDate.class), rs.getLong("visitors"),
						rs.getLong("returners"), rs.getLong("visits"), rs.getLong("views"), rs.getLong("duration_sec")),
				thisMonth.minusMonths(MONTHS - 1), thisMonth));
		return out;
	}

	/** 지난 달 숫자를 저장 (VisitPurgeJob, 원본이 지워지기 전에). 이미 있으면 그대로. 저장했으면 true */
	public boolean saveLastMonth() {
		LocalDate first = LocalDate.now(OFFICE).withDayOfMonth(1).minusMonths(1);
		Integer has = jdbc.queryForObject("SELECT count(*) FROM site_visitor_monthly WHERE month = ?", Integer.class,
				first);
		if (has != null && has > 0) {
			return false;
		}
		MonthRow m = month(first);
		return jdbc.update("""
				INSERT INTO site_visitor_monthly (month, visitors, returners, visits, views, duration_sec)
				VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (month) DO NOTHING""",
				first, m.visitors(), m.returning(), m.visits(), m.views(), m.durationSec()) > 0;
	}

	/** 공통 CTE: f = 거른 원본 줄(event 포함, tab · vn = 방문), pv = 화면 열기만 + i(처음부터) · j(끝부터) · n(방문의 화면 수) */
	private record Base(String sql, List<Object> args) {
	}

	private Base base(LocalDate from, LocalDate to, Boolean loggedIn, String locale) {
		return base(from.atStartOfDay(OFFICE).toInstant(), to.plusDays(1).atStartOfDay(OFFICE).toInstant(), loggedIn,
				locale);
	}

	private Base base(Instant from, Instant to, Boolean loggedIn, String locale) {
		List<Object> args = new ArrayList<>();
		args.add(Timestamp.from(from));
		args.add(Timestamp.from(to));
		StringBuilder filter = new StringBuilder("true");
		if (loggedIn != null) {
			filter.append(" AND v_logged_in = ?");
			args.add(loggedIn);
		}
		if (locale != null) {
			filter.append(" AND v_locale = ?");
			args.add(locale);
		}
		String sql = """
				WITH r AS (
				    SELECT tab, seq, at, path, event, ref_host, locale, logged_in, visitor,
				           CASE WHEN at - lag(at) OVER (PARTITION BY tab ORDER BY at, seq) <= interval '30 minutes'
				                THEN 0 ELSE 1 END AS nv
				    FROM site_pageviews WHERE at >= ? AND at < ?),
				g AS (
				    SELECT r.*, sum(nv) OVER (PARTITION BY tab ORDER BY at, seq ROWS UNBOUNDED PRECEDING) AS vn FROM r),
				x AS (
				    SELECT g.*, first_value(logged_in) OVER vis AS v_logged_in, first_value(locale) OVER vis AS v_locale,
				           first_value(ref_host) OVER vis AS v_ref
				    FROM g WINDOW vis AS (PARTITION BY tab, vn ORDER BY at, seq)),
				f AS (SELECT * FROM x WHERE %s),
				pv AS (
				    SELECT f.*, row_number() OVER (PARTITION BY tab, vn ORDER BY at, seq) AS i,
				           row_number() OVER (PARTITION BY tab, vn ORDER BY at DESC, seq DESC) AS j,
				           count(*) OVER (PARTITION BY tab, vn) AS n
				    FROM f WHERE event IS NULL)
				""".formatted(filter);
		return new Base(sql, args);
	}

	/**
	 * 90일 지난 원본을 날짜(한국) · 화면 · 언어 · 로그인별 합계로 옮기고 지움 (VisitPurgeJob, #173). [옮긴 합계 줄, 지운 원본 줄]
	 * 방문의 언어 · 로그인은 첫 화면 기준 (flow 와 같음). 이미 있는 합계 줄에는 더함
	 */
	@Transactional
	public int[] rollup() {
		Instant cutoff = LocalDate.now(OFFICE).minusDays(RAW_DAYS - 1).atStartOfDay(OFFICE).toInstant();
		Base old = base(Instant.EPOCH, cutoff, null, null);
		int rows = jdbc.update(old.sql() + """
				INSERT INTO site_page_daily (day, path, locale, logged_in, views, entries, exits, bounces)
				SELECT (at AT TIME ZONE 'Asia/Seoul')::date, path, v_locale, v_logged_in, count(*),
				       count(*) FILTER (WHERE i = 1), count(*) FILTER (WHERE j = 1), count(*) FILTER (WHERE n = 1)
				FROM pv GROUP BY 1, 2, 3, 4
				ON CONFLICT (day, path, locale, logged_in) DO UPDATE SET
				    views = site_page_daily.views + EXCLUDED.views,
				    entries = site_page_daily.entries + EXCLUDED.entries,
				    exits = site_page_daily.exits + EXCLUDED.exits,
				    bounces = site_page_daily.bounces + EXCLUDED.bounces""", old.args().toArray());
		int deleted = jdbc.update("DELETE FROM site_pageviews WHERE at < ?", Timestamp.from(cutoff));
		return new int[] { rows, deleted };
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
