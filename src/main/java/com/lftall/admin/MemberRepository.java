package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.User;

/** 회원 관리 (6-5, #45) — users · member_sanctions. 관리자 계정(role ADMIN)은 회원이 아님. SQL 은 JdbcTemplate 로 직접 */
@Repository
public class MemberRepository {

	/** 목록 한 줄 (이력 · 정지 정보 빼고) */
	public record Row(UUID id, UUID profileId, String name, String role, String email, User.Status status, Instant joinedAt,
			Instant lastSeenAt, String loginMethod, String discord, Boolean verified, long postings, long applies,
			long reportsReceived, int warns, boolean suspendPerm, Instant suspendedUntil,
			Instant withdrawRequestedAt) {
	}

	/** 이력 한 줄. adminLevel · adminName 이 null 이면 자동 처리 */
	public record Sanction(UUID userId, String type, String days, String reason, String memo, String adminLevel,
			String adminName, Instant at) {
	}

	/** 처리할 회원 (FOR UPDATE) */
	public record Target(UUID id, String name, User.Status status, boolean suspendPerm) {
	}

	/** 이름: 구단 이름 → 선수 닉네임 → 가입 때 이름 */
	private static final String NAME = "COALESCE(o.name, p.nickname::text, u.display_name)";

	private final JdbcTemplate jdbc;

	public MemberRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 목록. q = 이름 · 이메일 일부 (대소문자 무시), role = PLAYER · ORG · HOST, status = ACTIVE · SUSPENDED · WITHDRAWING · EXPIRING
	 * (EXPIRING = 기간 정지가 dayEnd 전에 끝남). 최근 가입순 limit 명
	 */
	public List<Row> list(String q, String role, String status, Instant dayEnd, int limit) {
		var where = new ArrayList<String>();
		var args = new ArrayList<Object>();
		where.add("u.role IN ('PLAYER', 'ORG', 'HOST') AND u.status <> 'DELETED'"); // 개인정보를 지운 회원은 빼고 (6-9)
		if (q != null) {
			String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			where.add("(" + NAME + " ILIKE ? OR u.email::text ILIKE ?)");
			args.add(like);
			args.add(like);
		}
		if (role != null) {
			where.add("u.role = ?");
			args.add(role);
		}
		if ("EXPIRING".equals(status)) {
			where.add("u.status = 'SUSPENDED' AND NOT u.suspend_perm AND u.suspended_until < ?");
			args.add(Timestamp.from(dayEnd));
		}
		else if (status != null) {
			where.add("u.status = ?");
			args.add(status);
		}
		args.add(limit);
		return jdbc.query("""
				SELECT u.id, CASE WHEN u.role = 'ORG' THEN o.id ELSE p.id END AS profile_id,
				       %s AS name, u.role, u.email::text AS email, u.status, u.created_at,
				       COALESCE(u.last_seen_at, u.created_at) AS last_seen_at,
				       CASE WHEN u.password_hash IS NOT NULL THEN '이메일'
				            ELSE COALESCE((SELECT CASE i.provider WHEN 'GOOGLE' THEN '구글' ELSE '디스코드' END
				                             FROM user_identities i WHERE i.user_id = u.id
				                            ORDER BY i.linked_at, i.id LIMIT 1), '이메일') END AS login_method,
				       COALESCE((SELECT COALESCE(i.handle, i.display_name, '연결됨') FROM user_identities i
				                  WHERE i.user_id = u.id AND i.provider = 'DISCORD'), '미연결') AS discord,
				       o.verified,
				       CASE WHEN u.role = 'ORG' THEN (SELECT count(*) FROM postings x WHERE x.org_id = o.id)
				            ELSE (SELECT count(*) FROM clan_recruits x
				                   WHERE x.author_user_id = u.id AND x.status <> 'DRAFT' AND x.deleted_at IS NULL)
				               + (SELECT count(*) FROM board_posts x WHERE x.author_user_id = u.id) END AS postings,
				       (SELECT count(*) FROM applications a
				         WHERE a.player_user_id = u.id AND a.canceled_at IS NULL) AS applies,
				       (SELECT count(*) FROM reports r JOIN report_cases c ON c.id = r.case_id
				         WHERE (c.kind = 'POSTING' AND c.target_id IN (SELECT x.id FROM postings x WHERE x.org_id = o.id))
				            OR (c.kind = 'ORG' AND c.target_id = o.id)
				            OR (c.kind = 'PROFILE' AND c.target_id = p.id)
				            OR (c.kind = 'RECRUIT' AND c.target_id IN (
				                    SELECT x.id FROM clan_recruits x JOIN clans cl ON cl.id = x.clan_id
				                     WHERE cl.leader_user_id = u.id))) AS reports_received,
				       u.warn_count, u.suspend_perm, u.suspended_until, u.withdraw_requested_at
				  FROM users u
				  LEFT JOIN player_profiles p ON p.user_id = u.id
				  LEFT JOIN orgs o ON o.owner_user_id = u.id
				 WHERE %s
				 ORDER BY u.created_at DESC, u.id DESC
				 LIMIT ?""".formatted(NAME, String.join(" AND ", where)), this::row, args.toArray());
	}

	/** 회원들의 이력 — 최신순 */
	public List<Sanction> sanctions(Collection<UUID> userIds) {
		if (userIds.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT s.user_id, s.type, s.days, s.reason, s.memo, a.level, a.name, s.created_at
				  FROM member_sanctions s LEFT JOIN admin_accounts a ON a.id = s.admin_id
				 WHERE s.user_id = ANY (?::uuid[])
				 ORDER BY s.created_at DESC, s.id DESC""",
				(rs, i) -> new Sanction(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
						rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), instant(rs, "created_at")),
				(Object) userIds.stream().map(UUID::toString).toArray(String[]::new));
	}

	/** 처리할 회원을 잠금. 관리자 계정 · 개인정보를 지운 회원 · 없는 회원은 빈 값 (→ 404) */
	public Optional<Target> lock(UUID id) {
		return jdbc.query("""
				SELECT u.id, %s AS name, u.status, u.suspend_perm
				  FROM users u
				  LEFT JOIN player_profiles p ON p.user_id = u.id
				  LEFT JOIN orgs o ON o.owner_user_id = u.id
				 WHERE u.id = ? AND u.role IN ('PLAYER', 'ORG', 'HOST') AND u.status <> 'DELETED'
				   FOR UPDATE OF u""".formatted(NAME),
				(rs, i) -> new Target(rs.getObject(1, UUID.class), rs.getString(2), User.Status.valueOf(rs.getString(3)), rs.getBoolean(4)),
				id).stream().findFirst();
	}

	/** 정지 — 이미 정지 중이어도 새 기간으로 바꿈 (지금부터). until = null 이면 영구 */
	public void suspend(UUID id, Instant until) {
		jdbc.update("""
				UPDATE users SET status = 'SUSPENDED', suspend_perm = ?, suspended_until = ? WHERE id = ?""",
				until == null, until == null ? null : Timestamp.from(until), id);
	}

	/** 정지 해제 (경고 수는 그대로) */
	public void unsuspend(UUID id) {
		jdbc.update("""
				UPDATE users SET status = 'ACTIVE', suspend_perm = false, suspended_until = NULL
				 WHERE id = ? AND status = 'SUSPENDED'""", id);
	}

	/** 기간이 끝난 정지 회원 → ACTIVE. 풀린 회원 id 들 (작업이 하나씩 이력 · 알림) */
	public List<UUID> releaseExpired() {
		return jdbc.queryForList("""
				UPDATE users SET status = 'ACTIVE', suspended_until = NULL
				 WHERE status = 'SUSPENDED' AND NOT suspend_perm AND suspended_until <= now()
				RETURNING id""", UUID.class);
	}

	private Row row(ResultSet rs, int i) throws SQLException {
		boolean org = "ORG".equals(rs.getString("role"));
		return new Row(rs.getObject("id", UUID.class), rs.getObject("profile_id", UUID.class), rs.getString("name"),
				rs.getString("role"), rs.getString("email"), User.Status.valueOf(rs.getString("status")), instant(rs, "created_at"), instant(rs, "last_seen_at"),
				rs.getString("login_method"), rs.getString("discord"), org ? rs.getBoolean("verified") : null,
				rs.getLong("postings"), rs.getLong("applies"), rs.getLong("reports_received"), rs.getInt("warn_count"),
				rs.getBoolean("suspend_perm"), instant(rs, "suspended_until"), instant(rs, "withdraw_requested_at"));
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

}
