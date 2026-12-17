package com.lftall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.common.error.ApiException;

/**
 * 로그인 세션 (V7 sessions). 쿠키 lftall_session 값 = 랜덤 토큰, DB 에는 SHA-256 해시만.
 * - 30일 유효, 쓸 때마다 연장 (1시간에 한 번만 UPDATE → 요청마다 쓰기 안 함)
 * - 로그아웃 · 정지 · 탈퇴 = 줄 삭제 → 다음 요청부터 바로 끊김
 * - 관리자는 12시간 고정 (연장 안 함), 비활성화(DISABLED)되면 바로 끊김 (2026-10-12 결정, #37)
 * SQL 은 SessionRepository.
 */
@Service
public class SessionService {

	public static final Duration TTL = Duration.ofDays(30);
	public static final Duration ADMIN_TTL = Duration.ofHours(12);
	private static final Duration TOUCH_EVERY = Duration.ofHours(1);

	private static final SecureRandom RANDOM = new SecureRandom();

	/** 로그인한 사람 — 필터가 SecurityContext 에 넣습니다 */
	public record AuthSession(UUID sessionId, UUID userId, User.Role role) {

		/** 비로그인 401, 선수 아니면 403 NOT_PLAYER (#223) */
		public static void requirePlayer(AuthSession viewer) {
			if (viewer == null) {
				throw ApiException.unauthorized();
			}
			if (viewer.role() != User.Role.PLAYER) {
				throw ApiException.notPlayer();
			}
		}
	}

	private final SessionRepository sessions;

	public SessionService(SessionRepository sessions) {
		this.sessions = sessions;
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
		sessions.insert(userId, hash(token), now, expiresAt, truncate(userAgent, 300), ip);
		sessions.touchUser(userId, now);
		return token;
	}

	/** 토큰 → 로그인한 사람. 없음 · 만료 · 정지 · 탈퇴 대기면 빈 값. */
	@Transactional
	public Optional<AuthSession> resolve(String token) {
		if (token == null || token.isBlank() || token.length() > 100) {
			return Optional.empty();
		}
		var rows = sessions.live(hash(token));
		if (rows.isEmpty()) {
			return Optional.empty();
		}
		var r = rows.getFirst();
		Instant now = Instant.now();
		if (r.role() != User.Role.ADMIN && r.lastUsedAt().isBefore(now.minus(TOUCH_EVERY))) {
			sessions.extend(r.sessionId(), now, now.plus(TTL));
			sessions.touchUser(r.userId(), now);
		}
		return Optional.of(new AuthSession(r.sessionId(), r.userId(), r.role()));
	}

	/** refresh: 지금 세션을 지우고 새 토큰 발급 (토큰이 새도 오래 못 쓰게). 관리자는 끝나는 시각 그대로 */
	@Transactional
	public Optional<String> rotate(String token, String userAgent, String ip) {
		return resolve(token).map(s -> {
			Instant expires = sessions.delete(s.sessionId());
			return create(s.userId(), s.role() == User.Role.ADMIN ? expires : Instant.now().plus(TTL), userAgent, ip);
		});
	}

	/** 로그아웃 */
	@Transactional
	public void revoke(String token) {
		if (token != null && !token.isBlank()) {
			sessions.deleteByToken(hash(token));
		}
	}

	/** 이 회원의 모든 세션 끊기 (정지 · 탈퇴 · 비밀번호 변경) */
	@Transactional
	public int revokeAll(UUID userId) {
		return sessions.deleteByUser(userId);
	}

	/** 만료된 세션 정리 — SessionPurgeJob 이 매일 부름 */
	@Transactional
	public int purgeExpired() {
		return sessions.deleteExpired();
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
