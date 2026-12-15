package com.lftall.site;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.error.ApiException;
import com.lftall.common.security.WebProxyClientIpFilter;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자가 쓰는 IP (#195). 이 IP 나 관리자 계정으로 들어온 방문 · 조회는 통계와 조회수에서 뺌.
 * - 기억: 관리자 계정 요청이 올 때 (AdminIpFilter). 실제 사용자 IP 일 때만 (Vercel 서버 IP 는 안 기억)
 * - 내 컴퓨터 주소(127.0.0.1 · ::1)는 기억 안 함 (로컬 개발 · 테스트에서 모든 방문이 빠지지 않게)
 * - 같은 IP 는 이 서버에서 한 시간에 한 번만 DB 에 씀
 * - 마지막으로 본 뒤 30일 지나면 안 씀 + VisitPurgeJob 이 지움
 */
@Service
public class AdminIps {

	/** 기억하는 기간 */
	static final int KEEP_DAYS = 30;

	private static final Duration WRITE_EVERY = Duration.ofHours(1);

	/** GET /api/admin/visits/ips 한 줄 */
	public record AdminIp(String ip, Instant firstSeenAt, Instant lastSeenAt) {
	}

	private final JdbcTemplate jdbc;
	private final AuditLog audit;

	/** IP → 이 서버가 마지막으로 DB 에 쓴 때 */
	private final Map<String, Instant> written = new ConcurrentHashMap<>();

	public AdminIps(JdbcTemplate jdbc, AuditLog audit) {
		this.jdbc = jdbc;
		this.audit = audit;
	}

	/** 관리자 계정 요청이면 그 IP 를 기억 */
	public void remember(HttpServletRequest req, AuthSession me) {
		if (me == null || me.role() != User.Role.ADMIN || req.getAttribute(WebProxyClientIpFilter.REAL_IP) == null) {
			return;
		}
		String ip = req.getRemoteAddr();
		if (ip == null || ip.isBlank() || isLoopback(ip)) {
			return;
		}
		Instant now = Instant.now();
		Instant last = written.get(ip);
		if (last != null && last.plus(WRITE_EVERY).isAfter(now)) {
			return;
		}
		written.put(ip, now);
		jdbc.update("""
				INSERT INTO admin_ips (ip) VALUES (?::inet)
				ON CONFLICT (ip) DO UPDATE SET last_seen_at = now()""", ip);
	}

	/** 통계 · 조회수에서 뺄 요청인지: 관리자 계정이거나 관리자 IP */
	public boolean skip(AuthSession me) {
		if (me != null && me.role() == User.Role.ADMIN) {
			return true;
		}
		return isAdminIp(currentIp());
	}

	/** 최근 30일 안에 관리자가 쓴 IP 인지 */
	public boolean isAdminIp(String ip) {
		String v = WebProxyClientIpFilter.ipLiteral(ip);
		if (v == null) {
			return false;
		}
		Boolean hit = jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM admin_ips
				               WHERE ip = ?::inet AND last_seen_at > now() - make_interval(days => ?))""",
				Boolean.class, v, KEEP_DAYS);
		return Boolean.TRUE.equals(hit);
	}

	/** 기억된 IP 목록 (최근 본 순) */
	public List<AdminIp> list() {
		return jdbc.query("""
				SELECT host(ip) AS ip, first_seen_at, last_seen_at FROM admin_ips
				WHERE last_seen_at > now() - make_interval(days => ?)
				ORDER BY last_seen_at DESC""",
				(rs, i) -> new AdminIp(rs.getString("ip"), rs.getObject("first_seen_at", OffsetDateTime.class).toInstant(),
						rs.getObject("last_seen_at", OffsetDateTime.class).toInstant()),
				KEEP_DAYS);
	}

	/** DELETE /api/admin/visits/ips?ip= — 지우고 감사 기록. 없는 IP · 이상한 값이면 404 */
	@Transactional
	public void delete(Admin admin, String ip, String requestIp) {
		String v = WebProxyClientIpFilter.ipLiteral(ip);
		if (v == null || jdbc.update("DELETE FROM admin_ips WHERE ip = ?::inet", v) == 0) {
			throw ApiException.notFound();
		}
		written.remove(v);
		audit.write(admin, new Entry("통계 제외 IP 삭제", Category.SITE, Tone.banner, "ADMIN_IP", v, "관리자 IP · " + v,
				null, null), requestIp);
	}

	/** 30일 지난 IP 지움 (VisitPurgeJob) */
	public int purge() {
		written.clear();
		return jdbc.update("DELETE FROM admin_ips WHERE last_seen_at < now() - make_interval(days => ?)", KEEP_DAYS);
	}

	private static boolean isLoopback(String ip) {
		return ip.startsWith("127.") || ip.equals("::1") || ip.equals("0:0:0:0:0:0:0:1");
	}

	/** 지금 요청의 IP (요청 밖이면 null) */
	private static String currentIp() {
		if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a) {
			return a.getRequest().getRemoteAddr();
		}
		return null;
	}

}
