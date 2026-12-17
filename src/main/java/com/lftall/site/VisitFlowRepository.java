package com.lftall.site;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.site.VisitFlowService.Engagement;
import com.lftall.site.VisitFlowService.MonthRow;
import com.lftall.site.VisitFlowService.PageRow;
import com.lftall.site.VisitFlowService.RefRow;

/**
 * 「방문 흐름」 집계 SQL (#173 · #189). 원본 site_pageviews + 지난 날 합계 site_page_daily + 달 숫자 site_visitor_monthly.
 * 기간 · 거르기 검사와 합치기는 VisitFlowService 에 (#217)
 */
@Repository
public class VisitFlowRepository {

	static final ZoneId OFFICE = VisitService.OFFICE;

	/** 퍼널 숫자 6개: 방문 · 가입 화면 · 가입 완료 · 공고 상세 · 지원 창 · 지원 완료 */
	record Funnel(long visits, long signupPage, long signupDone, long postingPage, long applyOpened, long applyDone) {
	}

	private final JdbcTemplate jdbc;

	public VisitFlowRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 화면마다 숫자 (원본 + 지난 날 합계). 날짜는 한국 날짜, 포함 */
	public List<PageRow> pages(LocalDate f, LocalDate t, Boolean loggedIn, String locale) {
		Base base = base(f, t, loggedIn, locale);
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
		return jdbc.query(base.sql() + """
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
	}

	/** 들어온 곳 TOP (원본만) */
	public List<RefRow> referrers(LocalDate from, LocalDate to, Boolean loggedIn, String locale, int limit) {
		Base raw = base(from, to, loggedIn, locale);
		return jdbc.query(raw.sql() + """
				SELECT v_ref AS host, count(*) AS visits FROM pv WHERE i = 1
				GROUP BY v_ref ORDER BY visits DESC, host NULLS FIRST LIMIT """ + " " + limit,
				(rs, i) -> new RefRow(rs.getString("host"), rs.getLong("visits")),
				raw.args().toArray());
	}

	/** 가입 · 지원 퍼널 (원본만) */
	public Funnel funnel(LocalDate from, LocalDate to, Boolean loggedIn, String locale) {
		Base raw = base(from, to, loggedIn, locale);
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
		return new Funnel((long) funnel[0], (long) funnel[1], (long) funnel[2], (long) funnel[3], (long) funnel[4],
				(long) funnel[5]);
	}

	/** 세션 시간 · 사람 수 (원본만) */
	public Engagement engagement(LocalDate from, LocalDate to, Boolean loggedIn, String locale) {
		return engagement(base(from, to, loggedIn, locale));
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

	/** 저장된 달 숫자 [from, toExclusive), 새 달부터 */
	public List<MonthRow> savedMonths(LocalDate from, LocalDate toExclusive) {
		return jdbc.query("""
				SELECT month, visitors, returners, visits, views, duration_sec FROM site_visitor_monthly
				WHERE month >= ? AND month < ? ORDER BY month DESC""",
				(rs, i) -> new MonthRow(rs.getObject("month", LocalDate.class), rs.getLong("visitors"),
						rs.getLong("returners"), rs.getLong("visits"), rs.getLong("views"), rs.getLong("duration_sec")),
				from, toExclusive);
	}

	public boolean monthSaved(LocalDate first) {
		Integer has = jdbc.queryForObject("SELECT count(*) FROM site_visitor_monthly WHERE month = ?", Integer.class,
				first);
		return has != null && has > 0;
	}

	/** 이미 있으면 그대로. 저장했으면 true */
	public boolean insertMonth(MonthRow m) {
		return jdbc.update("""
				INSERT INTO site_visitor_monthly (month, visitors, returners, visits, views, duration_sec)
				VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (month) DO NOTHING""",
				m.month(), m.visitors(), m.returning(), m.visits(), m.views(), m.durationSec()) > 0;
	}

	/** cutoff 전 원본을 합계로 옮기고 지움. [옮긴 합계 줄, 지운 원본 줄] */
	public int[] rollup(Instant cutoff) {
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

}
