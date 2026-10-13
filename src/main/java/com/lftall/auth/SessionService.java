package com.lftall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인 세션 (V7 sessions). 쿠키 lftall_session 값 = 랜덤 토큰, DB 에는 SHA-256 해시만.
 * - 30일 유효, 쓸 때마다 연장 (1시간에 한 번만 UPDATE → 요청마다 쓰기 안 함)
 * - 로그아웃 · 정지 · 탈퇴 = 줄 삭제 → 다음 요청부터 바로 끊김
 * - 관리자는 12시간 고정 (연장 안 함), 비활성화(DISABLED)되면 바로 끊김 (2026-10-12 결정, #37)
 * 요청마다 불리는 곳이라 JPA 대신 JdbcTemplate 로 한 번에 조회합니다.
 */
@Service
public class SessionService {

	public static final Duration TTL = Duration.ofDays(30);
	public static final Duration ADMIN_TTL = Duration.ofHours(12);
	private static final Duration TOUCH_EVERY = Duration.ofHours(1);

	private static final SecureRandom RANDOM = new SecureRandom();

	/** 로그인한 사람 — 필터가 SecurityContext 에 넣습니다 */
	public record AuthSession(UUID sessionId, UUID userId, User.Role role) {
	}

	private final JdbcTemplate jdbc;

	public SessionService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 새 세션을 만들고 쿠키에 넣을 토큰(원본)을 돌려줍니다. 원본은 어디에도 저장하지 않습니다. */
	@Transactional
	public String create(UUID userId, String userAgent, String ip) {
		return create(userId, Instant.now().plus(TTL), userAgent, ip);
	}

	/** 관리자 세션 — 2단계 인증까지 통과했을 때만 (AdminAuthService) */
	@Transactional
	public String createAdmin(UUID userId, String userAgent, String ip) {
		return create(userId, Instant.now().plus(ADMIN_TTL), userAgent, ip);
	}

	public static Duration ttl(User.Role role) {
		return role == User.Role.ADMIN ? ADMIN_TTL : TTL;
	}

	private String create(UUID userId, Instant expiresAt, String userAgent, String ip) {
		String token = newToken();
		Instant now = Instant.now();
		jdbc.update("""
				INSERT INTO sessions (user_id, token_hash, created_at, last_used_at, expires_at, user_agent, ip)
				VALUES (?, ?, ?, ?, ?, ?, ?::inet)
				""", userId, hash(token), Timestamp.from(now), Timestamp.from(now),
				Timestamp.from(expiresAt), truncate(userAgent, 300), ip);
		touchUser(userId, now);
		return token;
	}

	/** 토큰 → 로그인한 사람. 없음 · 만료 · 정지 · 탈퇴 대기면 빈 값. */
	@Transactional
	public Optional<AuthSession> resolve(String token) {
		if (token == null || token.isBlank() || token.length() > 100) {
			return Optional.empty();
		}
		List<Row> rows = jdbc.query("""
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
				User.Role.valueOf(rs.getString(3)), rs.getTimestamp(4).toInstant()), hash(token));
		if (rows.isEmpty()) {
			return Optional.empty();
		}
		Row r = rows.getFirst();
		Instant now = Instant.now();
		if (r.role() != User.Role.ADMIN && r.lastUsedAt().isBefore(now.minus(TOUCH_EVERY))) {
			jdbc.update("UPDATE sessions SET last_used_at = ?, expires_at = ? WHERE id = ?",
					Timestamp.from(now), Timestamp.from(now.plus(TTL)), r.sessionId());
			touchUser(r.userId(), now);
		}
		return Optional.of(new AuthSession(r.sessionId(), r.userId(), r.role()));
	}

	/** 마지막 접속 (관리자 회원 목록 lastSeenAt, #45) — 로그인할 때 + 세션을 늘릴 때(1시간마다) */
	private void touchUser(UUID userId, Instant now) {
		jdbc.update("UPDATE users SET last_seen_at = ? WHERE id = ?", Timestamp.from(now), userId);
	}

	/** refresh: 지금 세션을 지우고 새 토큰 발급 (토큰이 새도 오래 못 쓰게). 관리자는 끝나는 시각 그대로 */
	@Transactional
	public Optional<String> rotate(String token, String userAgent, String ip) {
		return resolve(token).map(s -> {
			Instant expires = jdbc.queryForObject("DELETE FROM sessions WHERE id = ? RETURNING expires_at",
					Timestamp.class, s.sessionId()).toInstant();
			return create(s.userId(), s.role() == User.Role.ADMIN ? expires : Instant.now().plus(TTL), userAgent, ip);
		});
	}

	/** 로그아웃 */
	@Transactional
	public void revoke(String token) {
		if (token != null && !token.isBlank()) {
			jdbc.update("DELETE FROM sessions WHERE token_hash = ?", hash(token));
		}
	}

	/** 이 회원의 모든 세션 끊기 (정지 · 탈퇴 · 비밀번호 변경) */
	@Transactional
	public int revokeAll(UUID userId) {
		return jdbc.update("DELETE FROM sessions WHERE user_id = ?", userId);
	}

	/** 만료된 세션 정리 — 나중에 @Scheduled + ShedLock 에서 부름 */
	@Transactional
	public int purgeExpired() {
		return jdbc.update("DELETE FROM sessions WHERE expires_at <= now()");
	}

	private record Row(UUID sessionId, UUID userId, User.Role role, Instant lastUsedAt) {
	}

	private static String newToken() {
		byte[] bytes = new byte[32]; // 256비트
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	public static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String truncate(String s, int max) {
		return (s == null || s.length() <= max) ? s : s.substring(0, max);
	}

}
