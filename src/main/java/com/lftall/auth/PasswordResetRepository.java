package com.lftall.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 비밀번호 재설정 링크 표 (password_resets) + 새 비밀번호 저장. 규칙은 PasswordResetService 에 (#217) */
@Repository
public class PasswordResetRepository {

	/** 쓸 수 있는 링크 한 줄 */
	record Row(UUID id, UUID userId) {
	}

	private final JdbcTemplate jdbc;

	public PasswordResetRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** since 뒤에 만든 링크 수 */
	public int countSince(UUID userId, Instant since) {
		Integer n = jdbc.queryForObject(
				"SELECT count(*) FROM password_resets WHERE user_id = ? AND created_at > ?", Integer.class,
				userId, Timestamp.from(since));
		return n == null ? 0 : n;
	}

	/** 안 쓴 링크 모두 무효 */
	public void deleteUnused(UUID userId) {
		jdbc.update("DELETE FROM password_resets WHERE user_id = ? AND used_at IS NULL", userId);
	}

	public void insert(UUID userId, byte[] tokenHash, Instant now, Instant expiresAt) {
		jdbc.update("INSERT INTO password_resets (user_id, token_hash, created_at, expires_at) VALUES (?, ?, ?, ?)",
				userId, tokenHash, Timestamp.from(now), Timestamp.from(expiresAt));
	}

	/** 안 쓴 · 만료 전 · 관리자 아님 · 쓸 수 있는 회원의 링크 (FOR UPDATE — 두 번 못 쓰게) */
	public List<Row> usable(byte[] tokenHash) {
		return jdbc.query("""
				SELECT r.id, r.user_id
				  FROM password_resets r
				  JOIN users u ON u.id = r.user_id
				 WHERE r.token_hash = ?
				   AND r.used_at IS NULL
				   AND r.expires_at > now()
				   AND u.role <> 'ADMIN'
				   AND u.status IN ('ACTIVE', 'SUSPENDED')
				   FOR UPDATE OF r
				""", (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), tokenHash);
	}

	/** 새 비밀번호 + 메일 링크를 연 것 = 이메일 주인 확인 (#104) */
	public void setPassword(UUID userId, String passwordHash) {
		jdbc.update("UPDATE users SET password_hash = ?, email_verified_at = coalesce(email_verified_at, now()) WHERE id = ?",
				passwordHash, userId);
	}

	public void markUsed(UUID id) {
		jdbc.update("UPDATE password_resets SET used_at = now() WHERE id = ?", id);
	}

}
