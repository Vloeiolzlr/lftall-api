package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 관리자 계정 관리 (V6 admin_accounts) — 목록 · 초대 · 등급 · 활성/비활성 · 2단계 초기화 · 초대 수락 · 이름.
 * 초대 링크 토큰은 SHA-256 을 16진수 글자로 저장 (원본은 메일에만)
 */
@Repository
public class AdminAccountRepository {

	/** 목록 한 줄 — inviter · disabler 는 "그때 등급 + 이름" 을 함께 읽음 */
	public record Row(UUID id, UUID userId, String name, String email, String level, AdminStatus status,
			boolean twoFactor, Instant joinedAt, Instant lastLoginAt, String lastLocation, Instant invitedAt,
			Instant inviteExpiresAt, String inviterLevel, String inviterName, Instant disabledAt,
			String disablerLevel, String disablerName, String disabledReason) {
	}

	/** 처리할 대상 (FOR UPDATE 로 잠금) */
	public record Target(UUID id, UUID userId, String name, String email, String level, AdminStatus status,
			Instant inviteExpiresAt) {
	}

	private static final String TARGET_COLS = "id, user_id, name, email, level, status, invite_expires_at";

	private final JdbcTemplate jdbc;

	public AdminAccountRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 읽기 ───────────

	/** SUPER → OPERATOR, 그 안에서 등록(만든) 순 */
	public List<Row> list() {
		return jdbc.query("""
				SELECT a.id, a.user_id, a.name, a.email::text, a.level, a.status, a.totp_secret IS NOT NULL AS two_factor,
				       a.joined_at, a.last_login_at, a.last_location, a.invited_at, a.invite_expires_at,
				       i.level AS inviter_level, i.name AS inviter_name,
				       a.disabled_at, d.level AS disabler_level, d.name AS disabler_name, a.disabled_reason
				  FROM admin_accounts a
				  LEFT JOIN admin_accounts i ON i.id = a.invited_by
				  LEFT JOIN admin_accounts d ON d.id = a.disabled_by
				 ORDER BY a.level = 'SUPER' DESC, a.created_at, a.id
				""", this::row);
	}

	public Optional<Target> lock(UUID id) {
		return jdbc.query("SELECT " + TARGET_COLS + " FROM admin_accounts WHERE id = ? FOR UPDATE", this::target, id)
				.stream().findFirst();
	}

	/** 초대 링크로 찾기 (초대 중인 줄만). lock = 수락할 때 */
	public Optional<Target> byInvite(String tokenHash, boolean lock) {
		return jdbc.query("SELECT " + TARGET_COLS + " FROM admin_accounts WHERE invite_token_hash = ? AND status = 'INVITED'"
				+ (lock ? " FOR UPDATE" : ""), this::target, tokenHash).stream().findFirst();
	}

	public boolean adminEmailTaken(String email) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM admin_accounts WHERE email = ?::citext)", Boolean.class, email));
	}

	public boolean userEmailTaken(String email) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM users WHERE email = ?::citext)", Boolean.class, email));
	}

	/**
	 * 활성 SUPER 들을 잠그고 셈 — 두 SUPER 가 동시에 서로를 강등 · 비활성화해도 한 명은 남게
	 * (마지막 SUPER 강등 금지, BACKEND.md 관리자)
	 */
	public int lockActiveSupers() {
		return jdbc.queryForList("SELECT id FROM admin_accounts WHERE level = 'SUPER' AND status = 'ACTIVE' FOR UPDATE",
				UUID.class).size();
	}

	// ─────────── 초대 ───────────

	public UUID insertInvite(String name, String email, String level, UUID invitedBy, String tokenHash,
			Instant expiresAt) {
		return jdbc.queryForObject("""
				INSERT INTO admin_accounts (name, email, level, status, invite_token_hash, invite_expires_at, invited_by, invited_at)
				VALUES (?, ?, ?, 'INVITED', ?, ?, ?, now()) RETURNING id""", UUID.class, name, email, level, tokenHash,
				Timestamp.from(expiresAt), invitedBy);
	}

	/** 재발송 — 새 토큰 (이전 링크는 무효) · 72시간 다시 · 보낸 사람 바꿈 */
	public void renewInvite(UUID id, UUID invitedBy, String tokenHash, Instant expiresAt) {
		jdbc.update("""
				UPDATE admin_accounts SET invite_token_hash = ?, invite_expires_at = ?, invited_by = ?, invited_at = now()
				 WHERE id = ?""", tokenHash, Timestamp.from(expiresAt), invitedBy, id);
	}

	/** 초대 취소 — 아무 처리도 안 한 줄이라 지워도 다른 표의 참조가 없음 → 같은 이메일 다시 초대 가능 */
	public void deleteInvite(UUID id) {
		jdbc.update("DELETE FROM admin_accounts WHERE id = ? AND status = 'INVITED'", id);
	}

	/** 수락 — 회원 줄(role ADMIN) 만들고 관리자 ACTIVE. 2단계 인증은 첫 로그인 때 등록 */
	public UUID accept(UUID id, String email, String passwordHash, String name) {
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, passwordHash, name);
		jdbc.update("""
				UPDATE admin_accounts
				   SET user_id = ?, status = 'ACTIVE', joined_at = now(), invite_token_hash = NULL, invite_expires_at = NULL
				 WHERE id = ?""", userId, id);
		return userId;
	}

	// ─────────── 등급 · 활성/비활성 · 2단계 ───────────

	public void setLevel(UUID id, String level) {
		jdbc.update("UPDATE admin_accounts SET level = ? WHERE id = ?", level, id);
	}

	public void disable(UUID id, UUID by) {
		jdbc.update("""
				UPDATE admin_accounts SET status = 'DISABLED', disabled_at = now(), disabled_by = ?, disabled_reason = ''
				 WHERE id = ?""", by, id);
		deleteChallenges(id);
	}

	/** 다시 켜기 — 2단계 인증도 초기화 (다음 로그인 때 다시 등록) */
	public void enable(UUID id) {
		jdbc.update("""
				UPDATE admin_accounts
				   SET status = 'ACTIVE', disabled_at = NULL, disabled_by = NULL, disabled_reason = NULL,
				       totp_secret = NULL, totp_last_step = NULL
				 WHERE id = ?""", id);
	}

	public void resetTwoFactor(UUID id) {
		jdbc.update("UPDATE admin_accounts SET totp_secret = NULL, totp_last_step = NULL WHERE id = ?", id);
		deleteChallenges(id);
	}

	/** 로그인 중이던 challenge 도 버림 (비밀번호까지 맞춘 상태에서 코드만 남은 것) */
	private void deleteChallenges(UUID id) {
		jdbc.update("DELETE FROM admin_login_challenges WHERE admin_id = ?", id);
	}

	// ─────────── 이름 ───────────

	/** 관리자 이름 + 회원 표시 이름 같이. 예전 처리 기록의 이름(actor_name)은 그때 이름 그대로 */
	public void rename(UUID id, UUID userId, String name) {
		jdbc.update("UPDATE admin_accounts SET name = ? WHERE id = ?", name, id);
		jdbc.update("UPDATE users SET display_name = ? WHERE id = ?", name, userId);
	}

	// ─────────── 줄 → 레코드 ───────────

	private Row row(ResultSet rs, int i) throws SQLException {
		return new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("name"),
				rs.getString("email"), rs.getString("level"), AdminStatus.valueOf(rs.getString("status")), rs.getBoolean("two_factor"),
				instant(rs, "joined_at"), instant(rs, "last_login_at"), rs.getString("last_location"),
				instant(rs, "invited_at"), instant(rs, "invite_expires_at"), rs.getString("inviter_level"),
				rs.getString("inviter_name"), instant(rs, "disabled_at"), rs.getString("disabler_level"),
				rs.getString("disabler_name"), rs.getString("disabled_reason"));
	}

	private Target target(ResultSet rs, int i) throws SQLException {
		return new Target(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("name"),
				rs.getString("email"), rs.getString("level"), AdminStatus.valueOf(rs.getString("status")),
				instant(rs, "invite_expires_at"));
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

}
