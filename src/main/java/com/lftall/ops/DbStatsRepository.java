package com.lftall.ops;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** DB 상태 (#183) — PostgreSQL 통계 표만 읽음 */
@Repository
public class DbStatsRepository {

	/** 표 하나 (파티션 표는 조각 합계). rows 는 추정값 (VACUUM/ANALYZE 기준) */
	public record Table(String name, long bytes, long rows) {
	}

	/** 연결 수 (PgBouncer 뒤 실제 DB 연결) */
	public record Connections(long active, long idle, long total, long max) {
	}

	/** 오래 도는 쿼리. query 는 앞 200자 (값은 $1 같은 자리표시라 개인정보 없음) */
	public record LongQuery(long pid, Instant startedAt, long seconds, String state, String query) {
	}

	private final JdbcTemplate jdbc;

	public DbStatsRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public long databaseBytes() {
		return jdbc.queryForObject("SELECT pg_database_size(current_database())", Long.class);
	}

	/** 큰 표 limit 개 (색인 · TOAST 포함 크기) */
	public List<Table> largestTables(int limit) {
		return jdbc.query("""
				SELECT c.relname,
				       CASE WHEN c.relkind = 'p'
				            THEN (SELECT coalesce(sum(pg_total_relation_size(t.relid)), 0) FROM pg_partition_tree(c.oid) t)
				            ELSE pg_total_relation_size(c.oid) END AS bytes,
				       CASE WHEN c.relkind = 'p'
				            THEN (SELECT coalesce(sum(greatest(p.reltuples, 0)), 0) FROM pg_partition_tree(c.oid) t
				                    JOIN pg_class p ON p.oid = t.relid WHERE t.isleaf)
				            ELSE greatest(c.reltuples, 0) END AS rows
				  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
				 WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND NOT c.relispartition
				 ORDER BY bytes DESC, c.relname LIMIT ?""",
				(rs, i) -> new Table(rs.getString(1), rs.getLong(2), rs.getLong(3)), limit);
	}

	public Connections connections() {
		return jdbc.queryForObject("""
				SELECT count(*) FILTER (WHERE state = 'active'), count(*) FILTER (WHERE state = 'idle'), count(*),
				       current_setting('max_connections')::bigint
				  FROM pg_stat_activity WHERE datname = current_database() AND backend_type = 'client backend'""",
				(rs, i) -> new Connections(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
	}

	/** seconds 초 넘게 돌고 있는 쿼리 (이 조회 자신은 뺌) */
	public List<LongQuery> longQueries(int seconds) {
		return jdbc.query("""
				SELECT pid, query_start, extract(epoch FROM now() - query_start)::bigint, state, left(query, 200)
				  FROM pg_stat_activity
				 WHERE datname = current_database() AND backend_type = 'client backend' AND pid <> pg_backend_pid()
				   AND state <> 'idle' AND query_start < now() - make_interval(secs => ?)
				 ORDER BY query_start LIMIT 10""", (rs, i) -> {
			Timestamp t = rs.getTimestamp(2);
			return new LongQuery(rs.getLong(1), t == null ? null : t.toInstant(), rs.getLong(3), rs.getString(4),
					rs.getString(5));
		}, seconds);
	}

	/** 캐시 적중률 0~1 (DB 가 켜진 뒤 누적). 아직 읽은 게 없으면 null */
	public Double cacheHitRatio() {
		return jdbc.queryForObject("""
				SELECT sum(blks_hit)::float8 / nullif(sum(blks_hit) + sum(blks_read), 0)
				  FROM pg_stat_database WHERE datname = current_database()""", Double.class);
	}

	/** ShedLock 표: 예약 작업 이름 → 마지막 시작 시각 · 잠금 끝 시각 */
	public record JobLock(String name, Instant lockedAt, Instant lockUntil) {
	}

	public List<JobLock> jobLocks() {
		return jdbc.query("SELECT name, locked_at, lock_until FROM shedlock ORDER BY name",
				(rs, i) -> new JobLock(rs.getString(1), rs.getTimestamp(2).toInstant(),
						rs.getTimestamp(3).toInstant()));
	}

}
