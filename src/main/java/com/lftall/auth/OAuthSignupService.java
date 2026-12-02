package com.lftall.auth;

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
 * 소셜 첫 가입 대기 (V38 oauth_signups, #154).
 * 처음 보는 구글 · 디스코드 계정이면 계정 대신 여기 30분 저장 → 쿠키 lftall_oauth_signup 에 토큰.
 * 프론트 /signup/social 에서 회원 종류를 고르면 POST /api/auth/oauth/signup 이 꺼내서 가입시키고 지움.
 * 화면을 닫으면 아무 계정도 안 생기고, 줄은 30분 뒤 못 쓰게 되며 매일 정리됨.
 */
@Service
public class OAuthSignupService {

	public static final Duration TTL = Duration.ofMinutes(30);

	private static final SecureRandom RANDOM = new SecureRandom();

	/** 대기 중인 가입 — 제공자에서 받은 값 + 가입 화면에서 미리 고른 회원 종류(없으면 null) */
	public record Pending(UUID id, String provider, String providerUserId, String email, boolean emailVerified,
			String name, String handle, User.Role role) {
	}

	private final JdbcTemplate jdbc;

	public OAuthSignupService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 대기 줄을 만들고 쿠키에 넣을 토큰(원본)을 돌려줌. 같은 소셜 계정의 예전 대기 줄은 지움 */
	@Transactional
	public String create(OAuthLoginHandler.Profile p, User.Role role) {
		jdbc.update("DELETE FROM oauth_signups WHERE provider = ? AND provider_user_id = ?", p.provider(),
				p.providerUserId());
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		Instant now = Instant.now();
		jdbc.update("""
				INSERT INTO oauth_signups
				  (token_hash, provider, provider_user_id, email, email_verified, name, handle, role, created_at, expires_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", SessionService.hash(token), p.provider(), p.providerUserId(), p.email(), p.emailVerified(),
				p.name(), p.handle(), role == null || role == User.Role.ADMIN ? null : role.name(),
				Timestamp.from(now), Timestamp.from(now.plus(TTL)));
		return token;
	}

	/** 토큰 → 대기 줄. 없음 · 30분 지남이면 빈 값 */
	@Transactional(readOnly = true)
	public Optional<Pending> find(String token) {
		if (token == null || token.isBlank() || token.length() > 100) {
			return Optional.empty();
		}
		List<Pending> rows = jdbc.query("""
				SELECT id, provider, provider_user_id, email, email_verified, name, handle, role
				  FROM oauth_signups
				 WHERE token_hash = ? AND expires_at > now()
				""", (rs, i) -> new Pending(rs.getObject("id", UUID.class), rs.getString("provider"),
				rs.getString("provider_user_id"), rs.getString("email"), rs.getBoolean("email_verified"),
				rs.getString("name"), rs.getString("handle"),
				rs.getString("role") == null ? null : User.Role.valueOf(rs.getString("role"))),
				SessionService.hash(token));
		return rows.stream().findFirst();
	}

	/** 가입이 끝나면 지움 */
	@Transactional
	public void delete(UUID id) {
		jdbc.update("DELETE FROM oauth_signups WHERE id = ?", id);
	}

	/** 30분 지난 줄 정리 (SessionPurgeJob) */
	@Transactional
	public int purgeExpired() {
		return jdbc.update("DELETE FROM oauth_signups WHERE expires_at <= now()");
	}

}
