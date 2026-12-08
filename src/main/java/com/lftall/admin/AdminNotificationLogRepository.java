package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.admin.AdminNotificationLogDtos.AdminDelivery;
import com.lftall.admin.AdminNotificationLogDtos.AdminNotificationLog;
import com.lftall.admin.AdminNotificationLogDtos.LogMember;

/**
 * 관리자 알림 발송 기록 읽기 (#179) — notifications (월별 파티션, 90일) + notification_deliveries (DM · 이메일 줄, 90일).
 * 최근 알림순 LIMIT 건
 */
@Repository
public class AdminNotificationLogRepository {

	static final int LIMIT = 200;

	private static final String SELECT = """
			SELECT n.id, n.created_at, n.user_id, u.role, COALESCE(o.name, p.nickname::text, u.display_name) AS name,
			       u.email::text AS email, n.kind, n.title, n.href, n.read_at IS NOT NULL AS read,
			       dm.status AS dm_status, dm.reason AS dm_reason, dm.last_error AS dm_error,
			       dm.attempts AS dm_attempts, dm.sent_at AS dm_sent_at,
			       em.status AS em_status, em.reason AS em_reason, em.last_error AS em_error,
			       em.attempts AS em_attempts, em.sent_at AS em_sent_at, COALESCE(em.email_to, u.email::text) AS em_to
			  FROM notifications n
			  JOIN users u ON u.id = n.user_id
			  LEFT JOIN player_profiles p ON p.user_id = u.id
			  LEFT JOIN orgs o ON o.owner_user_id = u.id
			  LEFT JOIN notification_deliveries dm ON dm.notification_id = n.id AND dm.channel = 'DM'
			  LEFT JOIN notification_deliveries em ON em.notification_id = n.id AND em.channel = 'EMAIL'
			""";

	private static final String ORDER = " ORDER BY n.created_at DESC, n.id DESC LIMIT " + LIMIT;

	private final JdbcTemplate jdbc;

	public AdminNotificationLogRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 조건 (비면 안 거름) — q = 받는 회원 이름 · 이메일 · 알림 제목 일부, channel = DM · EMAIL, result = 그 채널 결과 */
	public record Filter(String q, String kind, String channel, String result) {
	}

	/** 전체 — 최근 90일 */
	public List<AdminNotificationLog> search(Filter f) {
		var where = new ArrayList<String>();
		var args = new ArrayList<Object>();
		where.add("n.created_at > now() - interval '90 days'");
		if (f.q() != null) {
			String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			where.add("(COALESCE(o.name, p.nickname::text, u.display_name) ILIKE ? OR u.email::text ILIKE ? OR n.title ILIKE ?)");
			args.add(like);
			args.add(like);
			args.add(like);
		}
		if (f.kind() != null) {
			where.add("n.kind = ?");
			args.add(f.kind());
		}
		String alias = "DM".equals(f.channel()) ? "dm" : "EMAIL".equals(f.channel()) ? "em" : null;
		if (alias != null && f.result() != null) {
			where.add(alias + ".status = ?");
			args.add(f.result());
		}
		else if (alias != null) {
			where.add(alias + ".id IS NOT NULL");
		}
		else if (f.result() != null) {
			where.add("(dm.status = ? OR em.status = ?)");
			args.add(f.result());
			args.add(f.result());
		}
		return jdbc.query(SELECT + " WHERE " + String.join(" AND ", where) + ORDER, this::map, args.toArray());
	}

	/** 그 회원이 받은 알림 */
	public List<AdminNotificationLog> byMember(UUID userId) {
		return jdbc.query(SELECT + " WHERE n.user_id = ?" + ORDER, this::map, userId);
	}

	/**
	 * 그 지원으로 구단에 간 "새 지원자" 알림 (Notifier.applicationReceived).
	 * 지원 저장과 알림이 한 트랜잭션이라 알림 시각 = 지원 시각 (now()), 받는 사람 = 구단 계정, 주소 = 그 공고 지원자 화면
	 */
	public List<AdminNotificationLog> byApplication(UUID applicationId) {
		return jdbc.query(SELECT + """
				  JOIN applications a ON a.id = ?
				  JOIN postings ap ON ap.id = a.posting_id
				  JOIN orgs ao ON ao.id = ap.org_id
				 WHERE n.created_at = a.applied_at AND n.user_id = ao.owner_user_id AND n.kind = 'POSTING'
				   AND n.href = '/me/org/postings/' || a.posting_id || '/applicants'""" + ORDER, this::map, applicationId);
	}

	public boolean memberExists(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM users WHERE id = ? AND status <> 'DELETED')", Boolean.class, userId));
	}

	public boolean applicationExists(UUID applicationId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM applications WHERE id = ?)", Boolean.class, applicationId));
	}

	private AdminNotificationLog map(ResultSet rs, int i) throws SQLException {
		return new AdminNotificationLog(rs.getObject("id", UUID.class).toString(), instant(rs, "created_at"),
				new LogMember(rs.getObject("user_id", UUID.class).toString(), rs.getString("role"), rs.getString("name"),
						rs.getString("email")),
				rs.getString("kind"), rs.getString("title"), rs.getString("href"), rs.getBoolean("read"),
				delivery(rs, "dm", null), delivery(rs, "em", rs.getString("em_to")));
	}

	private static AdminDelivery delivery(ResultSet rs, String p, String to) throws SQLException {
		String status = rs.getString(p + "_status");
		if (status == null) {
			return null;
		}
		return new AdminDelivery(status, rs.getString(p + "_reason"), rs.getString(p + "_error"),
				rs.getInt(p + "_attempts"), instant(rs, p + "_sent_at"), to);
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

}
