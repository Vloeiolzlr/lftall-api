package com.lftall.admin;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 관리자 계정 (V6 admin_accounts) · 로그인 challenge (V14). SQL 은 JdbcTemplate 로 직접 */
@Repository
public class AdminRepository {

	/** 지금 일하는 관리자 — 처리 기록 · decided_by 에 씀 */
	public record Admin(UUID id, UUID userId, String name, String email, AdminLevel level, AdminStatus status,
			String totpSecret, Long totpLastStep) {

		public boolean isSuper() {
			return level == AdminLevel.SUPER;
		}

		/** 처리 기록 · decidedBy 표시 이름 ("운영자 민지") */
		public String actorName() {
			return actorName(level.name(), name);
		}

		public static String actorName(String level, String name) {
			return ("SUPER".equals(level) ? "최고관리자 " : "운영자 ") + name;
		}

	}

	public record Challenge(UUID id, UUID adminId, String setupSecret, int attempts) {
	}

	private static final String COLS = """
			id, user_id, name, email, level, status, totp_secret, totp_last_step
			""";

	private final JdbcTemplate jdbc;

	public AdminRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 관리자 ───────────

	public Optional<Admin> byUser(UUID userId) {
		return jdbc.query("SELECT " + COLS + " FROM admin_accounts WHERE user_id = ?", this::map, userId).stream()
				.findFirst();
	}

	public Optional<Admin> byId(UUID id) {
		return jdbc.query("SELECT " + COLS + " FROM admin_accounts WHERE id = ?", this::map, id).stream().findFirst();
	}

	public boolean any() {
		return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM admin_accounts)", Boolean.class));
	}

	/** 첫 SUPER — 회원 줄(role ADMIN) + 관리자 줄(ACTIVE) */
	public UUID insertSuper(String email, String passwordHash, String name) {
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, passwordHash, name);
		return jdbc.queryForObject("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, joined_at)
				VALUES (?, ?, ?, 'SUPER', 'ACTIVE', now()) RETURNING id""", UUID.class, userId, name, email);
	}

	/**
	 * 코드가 맞음 → 이 칸 번호를 기록 (더 작은 칸만 덮어써서, 같은 코드를 동시에 두 번 내도 한 번만 통과).
	 * newSecret 이 있으면 2단계 인증 등록도 같이. ip = 접속 위치 (관리자 계정 목록에는 가려서 보여 줌, 6-8). 통과하면 true
	 */
	public boolean markLogin(UUID adminId, long step, String newSecret, String ip) {
		return jdbc.update("""
				UPDATE admin_accounts
				   SET totp_last_step = ?, totp_secret = coalesce(?, totp_secret), last_login_at = now(),
				       last_location = ?
				 WHERE id = ? AND status = 'ACTIVE' AND (totp_last_step IS NULL OR totp_last_step < ?)
				""", step, newSecret, ip, adminId, step) == 1;
	}

	// ─────────── challenge ───────────

	public void insertChallenge(UUID adminId, byte[] tokenHash, String setupSecret, Instant expiresAt) {
		jdbc.update("DELETE FROM admin_login_challenges WHERE admin_id = ?", adminId); // 새로 로그인하면 이전 것은 버림
		jdbc.update("""
				INSERT INTO admin_login_challenges (admin_id, token_hash, setup_secret, expires_at)
				VALUES (?, ?, ?, ?)""", adminId, tokenHash, setupSecret, Timestamp.from(expiresAt));
	}

	/** 만료 전 challenge (FOR UPDATE — 같은 challenge 로 동시에 코드를 내도 차례로) */
	public Optional<Challenge> challenge(byte[] tokenHash) {
		return jdbc.query("""
				SELECT id, admin_id, setup_secret, attempts FROM admin_login_challenges
				 WHERE token_hash = ? AND expires_at > now() FOR UPDATE""",
				(rs, i) -> new Challenge(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
						rs.getInt(4)), tokenHash).stream().findFirst();
	}

	public void countFail(UUID challengeId) {
		jdbc.update("UPDATE admin_login_challenges SET attempts = attempts + 1 WHERE id = ?", challengeId);
	}

	public void deleteChallenge(UUID challengeId) {
		jdbc.update("DELETE FROM admin_login_challenges WHERE id = ?", challengeId);
	}

	private Admin map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
		long step = rs.getLong(8);
		return new Admin(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
				AdminLevel.valueOf(rs.getString(5)), AdminStatus.valueOf(rs.getString(6)), rs.getString(7), rs.wasNull() ? null : step);
	}

	/** 첫 관리자 만들기 (AdminBootstrap) — 서버 여러 대가 동시에 켜져도 하나만 (트랜잭션 안에서) */
	public void lockAccounts() {
		jdbc.execute("LOCK TABLE admin_accounts IN EXCLUSIVE MODE");
	}

	public boolean userEmailExists(String email) {
		return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM users WHERE email = ?)",
				Boolean.class, email));
	}

}
