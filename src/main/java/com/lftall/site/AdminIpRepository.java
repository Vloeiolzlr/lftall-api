package com.lftall.site;

import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.site.AdminIps.AdminIp;

/** 관리자 IP 표 (#195 admin_ips). 기억 · 거르기 규칙은 AdminIps 에 (#217) */
@Repository
public class AdminIpRepository {

	private final JdbcTemplate jdbc;

	public AdminIpRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 처음이면 넣고, 있으면 마지막으로 본 때만 지금으로 */
	public void upsert(String ip) {
		jdbc.update("""
				INSERT INTO admin_ips (ip) VALUES (?::inet)
				ON CONFLICT (ip) DO UPDATE SET last_seen_at = now()""", ip);
	}

	/** 최근 days 일 안에 본 IP 인지 */
	public boolean seenWithin(String ip, int days) {
		Boolean hit = jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM admin_ips
				               WHERE ip = ?::inet AND last_seen_at > now() - make_interval(days => ?))""",
				Boolean.class, ip, days);
		return Boolean.TRUE.equals(hit);
	}

	/** 최근 days 일 안에 본 IP (최근 본 순) */
	public List<AdminIp> recent(int days) {
		return jdbc.query("""
				SELECT host(ip) AS ip, first_seen_at, last_seen_at FROM admin_ips
				WHERE last_seen_at > now() - make_interval(days => ?)
				ORDER BY last_seen_at DESC""",
				(rs, i) -> new AdminIp(rs.getString("ip"), rs.getObject("first_seen_at", OffsetDateTime.class).toInstant(),
						rs.getObject("last_seen_at", OffsetDateTime.class).toInstant()),
				days);
	}

	/** 지운 줄 수 */
	public int delete(String ip) {
		return jdbc.update("DELETE FROM admin_ips WHERE ip = ?::inet", ip);
	}

	public int deleteNotSeenFor(int days) {
		return jdbc.update("DELETE FROM admin_ips WHERE last_seen_at < now() - make_interval(days => ?)", days);
	}

}
