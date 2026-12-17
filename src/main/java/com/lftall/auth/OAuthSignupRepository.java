package com.lftall.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.auth.OAuthSignupService.Pending;

/** 소셜 첫 가입 대기 표 (V38 oauth_signups, #154). 규칙은 OAuthSignupService 에 (#217) */
@Repository
public class OAuthSignupRepository {

	private final JdbcTemplate jdbc;

	public OAuthSignupRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void deleteByAccount(String provider, String providerUserId) {
		jdbc.update("DELETE FROM oauth_signups WHERE provider = ? AND provider_user_id = ?", provider, providerUserId);
	}

	/** role = null 이면 아직 안 고름 */
	public void insert(byte[] tokenHash, OAuthLoginHandler.Profile p, String role, Instant now, Instant expiresAt) {
		jdbc.update("""
				INSERT INTO oauth_signups
				  (token_hash, provider, provider_user_id, email, email_verified, name, handle, role, created_at, expires_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", tokenHash, p.provider(), p.providerUserId(), p.email(), p.emailVerified(),
				p.name(), p.handle(), role, Timestamp.from(now), Timestamp.from(expiresAt));
	}

	/** 30분 안 지난 줄 */
	public Optional<Pending> find(byte[] tokenHash) {
		return jdbc.query("""
				SELECT id, provider, provider_user_id, email, email_verified, name, handle, role
				  FROM oauth_signups
				 WHERE token_hash = ? AND expires_at > now()
				""", (rs, i) -> new Pending(rs.getObject("id", UUID.class), rs.getString("provider"),
				rs.getString("provider_user_id"), rs.getString("email"), rs.getBoolean("email_verified"),
				rs.getString("name"), rs.getString("handle"),
				rs.getString("role") == null ? null : User.Role.valueOf(rs.getString("role"))),
				tokenHash).stream().findFirst();
	}

	public void delete(UUID id) {
		jdbc.update("DELETE FROM oauth_signups WHERE id = ?", id);
	}

	public int deleteExpired() {
		return jdbc.update("DELETE FROM oauth_signups WHERE expires_at <= now()");
	}

}
