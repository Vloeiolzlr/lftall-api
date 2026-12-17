package com.lftall.auth;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 가입 · 로그인에서 JPA(User) 말고 SQL 로 다루는 칸: 소셜 연결(user_identities) · 이메일 인증 시각 ·
 * 헤더 사진 · 구단 첫 줄 (#217). 규칙은 AuthService · OAuthLoginHandler 에.
 */
@Repository
public class AccountRepository {

	private final JdbcTemplate jdbc;

	public AccountRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 소셜 연결 ───────────

	public void insertIdentity(UUID userId, String provider, String providerUserId, String handle, String name) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle, display_name)
				VALUES (?, ?, ?, ?, ?)
				""", userId, provider, providerUserId, handle, name);
	}

	/** 이 소셜 계정이 연결된 회원 */
	public Optional<UUID> linkedUser(String provider, String providerUserId) {
		return jdbc.queryForList(
				"SELECT user_id FROM user_identities WHERE provider = ? AND provider_user_id = ?", UUID.class,
				provider, providerUserId).stream().findFirst();
	}

	/** 로그인할 때마다 디스코드 아이디 · 이름을 새 값으로 */
	public void updateIdentity(String provider, String providerUserId, String handle, String name) {
		jdbc.update("UPDATE user_identities SET handle = ?, display_name = ? WHERE provider = ? AND provider_user_id = ?",
				handle, name, provider, providerUserId);
	}

	/** 이 회원에 이 제공자(구글 · 디스코드) 계정이 이미 연결돼 있는지 */
	public boolean hasIdentity(UUID userId, String provider) {
		return !jdbc.queryForList(
				"SELECT provider_user_id FROM user_identities WHERE user_id = ? AND provider = ?", String.class,
				userId, provider).isEmpty();
	}

	public Optional<String> discordHandle(UUID userId) {
		return jdbc.queryForList(
				"SELECT handle FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'", String.class,
				userId).stream().findFirst();
	}

	// ─────────── 이메일 인증 (#104) ───────────

	public boolean emailVerified(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT email_verified_at IS NOT NULL FROM users WHERE id = ?", Boolean.class, userId));
	}

	public void markVerified(UUID userId) {
		jdbc.update("UPDATE users SET email_verified_at = now() WHERE id = ? AND email_verified_at IS NULL", userId);
	}

	/** 인증 안 된 비밀번호 계정이면 비밀번호를 지우고 인증 표시 — 바꾼 줄 수 (0 이면 이미 인증된 계정) */
	public int takeOverUnverified(UUID userId) {
		return jdbc.update("""
				UPDATE users SET password_hash = NULL, email_verified_at = now()
				 WHERE id = ? AND email_verified_at IS NULL""", userId);
	}

	// ─────────── 헤더 · 구단 ───────────

	/** 헤더 사진: 선수 프로필 사진 · 구단 로고 */
	public Optional<String> avatar(UUID userId) {
		return jdbc.queryForList("""
				SELECT avatar_url FROM player_profiles WHERE user_id = ? AND avatar_url <> ''
				UNION ALL
				SELECT logo_url FROM orgs WHERE owner_user_id = ? AND logo_url <> ''""", String.class,
				userId, userId).stream().findFirst();
	}

	/** 구단 계정 가입 때 만드는 구단 줄. gamesCsv = "OW2,VAL" */
	public void insertOrg(UUID ownerUserId, String name, String gamesCsv) {
		jdbc.update("INSERT INTO orgs (owner_user_id, name, games) VALUES (?, ?, string_to_array(?, ','))",
				ownerUserId, name, gamesCsv);
	}

}
