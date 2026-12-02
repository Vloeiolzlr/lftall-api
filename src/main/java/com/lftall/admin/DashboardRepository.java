package com.lftall.admin;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 관리자 대시보드 · 사이드바 건수 — 세기만 하는 SQL */
@Repository
public class DashboardRepository {

	/** 대기 중 구단 인증 — count · 3일 넘은 것 · 가장 오래된 신청 시각 */
	public record VerifyStat(long pending, long old, Instant oldestAt) {
	}

	/** 일별 추이를 셀 표 · 시각 칸 (SQL 에 그대로 붙이므로 여기 고정값만) */
	public enum Series {
		SIGNUP("users", "created_at", "role <> 'ADMIN'"),
		POSTING("postings", "created_at", "true"),
		APPLY("applications", "applied_at", "true");

		final String table;
		final String column;
		final String where;

		Series(String table, String column, String where) {
			this.table = table;
			this.column = column;
			this.where = where;
		}
	}

	private final JdbcTemplate jdbc;

	public DashboardRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public VerifyStat verify(Instant oldBefore) {
		return jdbc.queryForObject("""
				SELECT count(*), count(*) FILTER (WHERE submitted_at <= ?), min(submitted_at)
				  FROM org_verifications WHERE status = 'PENDING'""", (rs, i) -> {
			Timestamp t = rs.getTimestamp(3);
			return new VerifyStat(rs.getLong(1), rs.getLong(2), t == null ? null : t.toInstant());
		}, Timestamp.from(oldBefore));
	}

	/** 열린 신고 묶음 [전체, 긴급] */
	public long[] openReports() {
		return jdbc.queryForObject("""
				SELECT count(*), count(*) FILTER (WHERE urgent) FROM report_cases WHERE status = 'OPEN'""",
				(rs, i) -> new long[] { rs.getLong(1), rs.getLong(2) });
	}

	/** 열린 신고에서 많이 나온 사유 (urgentOnly = 긴급 묶음만) */
	public List<String> topReasons(boolean urgentOnly, int limit) {
		return jdbc.queryForList("""
				SELECT r.reason FROM reports r JOIN report_cases c ON c.id = r.case_id
				 WHERE c.status = 'OPEN'""" + (urgentOnly ? " AND c.urgent" : "") + """

				 GROUP BY r.reason ORDER BY count(*) DESC, min(r.created_at) LIMIT ?""", String.class, limit);
	}

	/** dayEnd 전에 끝나는 기간 정지 (영구 제외) — MemberJob 이 끝나는 시각에 풀어 줌 */
	public long suspensionsEndingBefore(Instant dayEnd) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM users
				 WHERE status = 'SUSPENDED' AND NOT suspend_perm AND suspended_until < ?""", Long.class,
				Timestamp.from(dayEnd));
	}

	/** from ~ to (zone 의 날짜) 하루씩 센 값. 빈 날은 0 */
	public List<Long> daily(Series s, LocalDate from, LocalDate to, String zone) {
		return jdbc.queryForList("""
				WITH c AS (
				    SELECT (%2$s AT TIME ZONE ?)::date AS day, count(*) AS n
				      FROM %1$s
				     WHERE %2$s >= (?::date)::timestamp AT TIME ZONE ? AND %3$s
				     GROUP BY 1)
				SELECT coalesce(c.n, 0) FROM generate_series(?::date, ?::date, interval '1 day') d
				  LEFT JOIN c ON c.day = d::date
				 ORDER BY d""".formatted(s.table, s.column, s.where), Long.class, zone, from, zone, from, to);
	}

	/** from ~ to 하루 방문자 수 (#98, site_visits.day 가 이미 한국 날짜). 빈 날은 0 */
	public List<Long> dailyVisitors(LocalDate from, LocalDate to) {
		return jdbc.queryForList("""
				WITH c AS (
				    SELECT day, count(*) AS n FROM site_visits WHERE day >= ? GROUP BY day)
				SELECT coalesce(c.n, 0) FROM generate_series(?::date, ?::date, interval '1 day') d
				  LEFT JOIN c ON c.day = d::date
				 ORDER BY d""", Long.class, from, from, to);
	}

	/** 그 시각에 모집 중이던 공고 (지금 숨김인 공고는 뺌, 지워진 공고는 셀 수 없음) */
	public long activePostingsAt(Instant at) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM postings
				 WHERE hidden_at IS NULL AND created_at <= ? AND (closed_at IS NULL OR closed_at > ?)""", Long.class,
				Timestamp.from(at), Timestamp.from(at));
	}

	public long activePostingsNow() {
		return jdbc.queryForObject("SELECT count(*) FROM postings WHERE status = 'OPEN' AND hidden_at IS NULL",
				Long.class);
	}

	/** 사이드바 배지 [구단 인증 대기, 클랜 심사 대기, 열린 분쟁, 열린 신고, 대회 승인 대기 + 수정됨 + 열린 제보(#150)] */
	public long[] counts() {
		return jdbc.queryForObject("""
				SELECT (SELECT count(*) FROM org_verifications WHERE status = 'PENDING'),
				       (SELECT count(*) FROM clan_reviews WHERE status = 'PENDING'),
				       (SELECT count(*) FROM clan_war_disputes WHERE status = 'OPEN'),
				       (SELECT count(*) FROM report_cases WHERE status = 'OPEN'),
				       (SELECT count(*) FROM tournaments WHERE status = 'PENDING' OR edited_at IS NOT NULL)
				       + (SELECT count(*) FROM tournament_tips WHERE status = 'OPEN')""",
				(rs, i) -> new long[] { rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5) });
	}

	/** 대회 할 일 [승인 대기, 승인 뒤 수정됨, 열린 제보] (#146 · #150) */
	public long[] tournaments() {
		return jdbc.queryForObject("""
				SELECT count(*) FILTER (WHERE status = 'PENDING'), count(*) FILTER (WHERE edited_at IS NOT NULL),
				       (SELECT count(*) FROM tournament_tips WHERE status = 'OPEN')
				FROM tournaments WHERE status = 'PENDING' OR edited_at IS NOT NULL""",
				(rs, i) -> new long[] { rs.getLong(1), rs.getLong(2), rs.getLong(3) });
	}

}
