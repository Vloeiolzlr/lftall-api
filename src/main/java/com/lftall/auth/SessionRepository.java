package com.lftall.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 로그인 세션 표 (V7 sessions) + 회원 마지막 접속 시각. 규칙(유효 기간 · 연장)은 SessionService 에 (#217).
 * 요청마다 불리는 곳이라 JPA 대신 JdbcTemplate 로 한 번에 조회합니다.
 */
@Repository
public class SessionRepository {

	/** 살아 있는 세션 한 줄 (회원 상태 · 관리자 상태까지 확인한 뒤) */
	record Row(UUID sessionId, UUID userId, User.Role role, Instant lastUsedAt) {
	}

	private final JdbcTemplate jdbc;

	public SessionRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void insert(UUID userId, byte[] tokenHash, Instant now, Instant expiresAt, String userAgent, String ip) {
		jdbc.update("""
				INSERT INTO sessions (user_id, token_hash, created_at, last_used_at, expires_at, user_agent, ip)
				VALUES (?, ?, ?, ?, ?, ?, ?::inet)
				""", userId, tokenHash, Timestamp.from(now), Timestamp.from(now),
				Timestamp.from(expiresAt), userAgent, ip);
	}

	/** 토큰 해시 → 세션. 없음 · 만료 · 정지 · 탈퇴 대기 · 비활성 관리자면 빈 목록 */
	public List<Row> live(byte[] tokenHash) {
		return jdbc.query("""
				SELECT s.id, s.user_id, u.role, s.last_used_at
				  FROM sessions s
				  JOIN users u ON u.id = s.user_id
				 WHERE s.token_hash = ?
				   AND s.expires_at > now()
				   AND (u.status = 'ACTIVE'
				        OR (u.status = 'SUSPENDED' AND NOT u.suspend_perm AND u.suspended_until <= now()))
				   AND (u.role <> 'ADMIN'
				        OR EXISTS (SELECT 1 FROM admin_accounts a WHERE a.user_id = u.id AND a.status = 'ACTIVE'))
				""", (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
				User.Role.valueOf(rs.getString(3)), rs.getTimestamp(4).toInstant()), tokenHash);
	}

	public void extend(UUID sessionId, Instant now, Instant expiresAt) {
		jdbc.update("UPDATE sessions SET last_used_at = ?, expires_at = ? WHERE id = ?",
				Timestamp.from(now), Timestamp.from(expiresAt), sessionId);
	}

	/** 마지막 접속 (관리자 회원 목록 lastSeenAt, #45) */
	public void touchUser(UUID userId, Instant now) {
		jdbc.update("UPDATE users SET last_seen_at = ? WHERE id = ?", Timestamp.from(now), userId);
	}

	/** 지우고 끝나는 시각을 돌려줌 */
	public Instant delete(UUID sessionId) {
		return jdbc.queryForObject("DELETE FROM sessions WHERE id = ? RETURNING expires_at",
				Timestamp.class, sessionId).toInstant();
	}

	public void deleteByToken(byte[] tokenHash) {
		jdbc.update("DELETE FROM sessions WHERE token_hash = ?", tokenHash);
	}

	public int deleteByUser(UUID userId) {
		return jdbc.update("DELETE FROM sessions WHERE user_id = ?", userId);
	}

	public int deleteExpired() {
		return jdbc.update("DELETE FROM sessions WHERE expires_at <= now()");
	}

}
