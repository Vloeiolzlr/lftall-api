package com.lftall.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 이메일 인증 코드 표 (#104, V24 email_codes). 규칙(횟수 · 만료)은 EmailCodeService 에 (#217) */
@Repository
public class EmailCodeRepository {

	/** 아직 안 쓴 · 만료 전 코드 한 줄 */
	record Row(UUID id, byte[] codeHash, int attempts) {
	}

	private final JdbcTemplate jdbc;

	public EmailCodeRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** since 뒤에 이 이메일로 보낸 코드 시각, 최근 것부터 */
	public List<Instant> sentSince(String email, Instant since) {
		return jdbc.queryForList(
				"SELECT created_at FROM email_codes WHERE email = ? AND created_at > ? ORDER BY created_at DESC",
				Timestamp.class, email, Timestamp.from(since)).stream().map(Timestamp::toInstant).toList();
	}

	public void deleteUnused(String email, EmailCodeService.Purpose purpose) {
		jdbc.update("DELETE FROM email_codes WHERE email = ? AND purpose = ? AND used_at IS NULL", email, purpose.name());
	}

	public void insert(String email, EmailCodeService.Purpose purpose, byte[] codeHash, Instant now, Instant expiresAt) {
		jdbc.update("""
				INSERT INTO email_codes (email, purpose, code_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?)
				""", email, purpose.name(), codeHash, Timestamp.from(now), Timestamp.from(expiresAt));
	}

	/** 가장 최근 코드 (FOR UPDATE — 동시에 확인해도 틀린 횟수가 바로 쌓이게) */
	public List<Row> latest(String email, EmailCodeService.Purpose purpose) {
		return jdbc.query("""
				SELECT id, code_hash, attempts FROM email_codes
				 WHERE email = ? AND purpose = ? AND used_at IS NULL AND expires_at > now()
				 ORDER BY created_at DESC LIMIT 1
				   FOR UPDATE
				""", (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getBytes(2), rs.getInt(3)), email, purpose.name());
	}

	public void addAttempt(UUID id) {
		jdbc.update("UPDATE email_codes SET attempts = attempts + 1 WHERE id = ?", id);
	}

	/** 씀 표시 — 이미 쓴 코드면 0 */
	public int markUsed(UUID id) {
		return jdbc.update("UPDATE email_codes SET used_at = now() WHERE id = ? AND used_at IS NULL", id);
	}

	public int deleteOld() {
		return jdbc.update("DELETE FROM email_codes WHERE created_at < now() - interval '1 day'");
	}

}
