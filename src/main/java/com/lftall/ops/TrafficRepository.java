package com.lftall.ops;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.ops.TrafficCounter.HourRow;
import com.lftall.ops.TrafficCounter.RouteRow;

/** 시간별 요청 수 표 (V47 traffic_hourly · traffic_route_hourly) */
@Repository
public class TrafficRepository {

	/** 시간 하나 (그래프 점) */
	public record Hour(Instant hourAt, long requests, long clientErrors, long serverErrors) {
	}

	/** API 하나의 기간 합계 */
	public record Route(String method, String route, long requests, long serverErrors, long totalMs, long maxMs) {
	}

	private final JdbcTemplate jdbc;

	public TrafficRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 메모리 숫자를 더함 — 같은 시각 줄이 있으면 (다른 서버 · 재시작 전 값) 거기에 더함 */
	@Transactional
	public void add(List<HourRow> rows) {
		for (HourRow h : rows) {
			Timestamp at = Timestamp.from(h.hourAt());
			jdbc.update("""
					INSERT INTO traffic_hourly AS t (hour_at, requests, client_errors, server_errors)
					VALUES (?, ?, ?, ?)
					ON CONFLICT (hour_at) DO UPDATE SET
					    requests = t.requests + EXCLUDED.requests,
					    client_errors = t.client_errors + EXCLUDED.client_errors,
					    server_errors = t.server_errors + EXCLUDED.server_errors""",
					at, h.requests(), h.clientErrors(), h.serverErrors());
			jdbc.batchUpdate("""
					INSERT INTO traffic_route_hourly AS t (hour_at, method, route, requests, server_errors, total_ms, max_ms)
					VALUES (?, ?, ?, ?, ?, ?, ?)
					ON CONFLICT (hour_at, method, route) DO UPDATE SET
					    requests = t.requests + EXCLUDED.requests,
					    server_errors = t.server_errors + EXCLUDED.server_errors,
					    total_ms = t.total_ms + EXCLUDED.total_ms,
					    max_ms = greatest(t.max_ms, EXCLUDED.max_ms)""", h.routes(), 200, (ps, r) -> {
				ps.setTimestamp(1, at);
				ps.setString(2, r.method());
				ps.setString(3, r.route());
				ps.setLong(4, r.requests());
				ps.setLong(5, r.serverErrors());
				ps.setLong(6, r.totalMs());
				ps.setLong(7, r.maxMs());
			});
		}
	}

	/** from 이후 시간별 줄 (빈 시간은 없음 — 서비스에서 0 으로 채움) */
	public List<Hour> hours(Instant from) {
		return jdbc.query("""
				SELECT hour_at, requests, client_errors, server_errors FROM traffic_hourly
				 WHERE hour_at >= ? ORDER BY hour_at""",
				(rs, i) -> new Hour(rs.getTimestamp(1).toInstant(), rs.getLong(2), rs.getLong(3), rs.getLong(4)),
				Timestamp.from(from));
	}

	/** from 이후 API 별 합계 */
	public List<Route> routes(Instant from) {
		return jdbc.query("""
				SELECT method, route, sum(requests), sum(server_errors), sum(total_ms), max(max_ms)
				  FROM traffic_route_hourly WHERE hour_at >= ?
				 GROUP BY method, route""",
				(rs, i) -> new Route(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
						rs.getLong(6)),
				Timestamp.from(from));
	}

	/** before 보다 오래된 줄 삭제 → 지운 줄 수 */
	public int purge(Instant before) {
		Timestamp t = Timestamp.from(before);
		return jdbc.update("DELETE FROM traffic_hourly WHERE hour_at < ?", t)
				+ jdbc.update("DELETE FROM traffic_route_hourly WHERE hour_at < ?", t);
	}

}
