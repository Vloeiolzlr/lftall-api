package com.lftall.discord;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 디스코드 연결 (user_identities 의 DISCORD 줄) · 봇 초대 기록 (discord_bot_invites, V13)
 */
@Repository
public class DiscordLinkRepository {

	/** 로그인 수단 — 비밀번호도 구글도 없으면 디스코드로 가입한 계정 */
	public record LoginInfo(boolean hasPassword, boolean google) {

		public boolean discordOnly() {
			return !hasPassword && !google;
		}

	}

	private final JdbcTemplate jdbc;

	public DiscordLinkRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 연결 ───────────

	public Optional<String> handle(UUID userId) {
		return jdbc.queryForList("SELECT handle FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'",
				String.class, userId).stream().findFirst();
	}

	/** 이 디스코드 계정을 쓰는 회원 */
	public Optional<UUID> owner(String discordId) {
		return jdbc.queryForList("SELECT user_id FROM user_identities WHERE provider = 'DISCORD' AND provider_user_id = ?",
				UUID.class, discordId).stream().findFirst();
	}

	/** 연결 (이미 다른 디스코드가 연결돼 있으면 바꿈) */
	public void link(UUID userId, String discordId, String handle, String name) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle, display_name)
				VALUES (?, 'DISCORD', ?, ?, ?)
				ON CONFLICT (user_id, provider) DO UPDATE
				SET provider_user_id = EXCLUDED.provider_user_id, handle = EXCLUDED.handle,
				    display_name = EXCLUDED.display_name,
				    linked_at = CASE WHEN user_identities.provider_user_id = EXCLUDED.provider_user_id
				                     THEN user_identities.linked_at ELSE now() END""",
				userId, discordId, handle, name);
	}

	public int unlink(UUID userId) {
		return jdbc.update("DELETE FROM user_identities WHERE user_id = ? AND provider = 'DISCORD'", userId);
	}

	public Optional<LoginInfo> loginInfo(UUID userId) {
		return jdbc.query("""
				SELECT u.password_hash IS NOT NULL AS has_password,
				       EXISTS (SELECT 1 FROM user_identities g WHERE g.user_id = u.id AND g.provider = 'GOOGLE') AS google
				FROM users u WHERE u.id = ?""",
				(rs, i) -> new LoginInfo(rs.getBoolean("has_password"), rs.getBoolean("google")), userId)
				.stream().findFirst();
	}

	/** 주어진 종류들의 DM 스위치를 모두 끔 (이메일 스위치는 줄이 없으면 기본값으로) */
	public void dmOff(UUID userId, List<String> kinds, List<Boolean> defaultEmail) {
		for (int i = 0; i < kinds.size(); i++) {
			jdbc.update("""
					INSERT INTO alert_prefs (user_id, kind, email, dm) VALUES (?, ?, ?, false)
					ON CONFLICT (user_id, kind) DO UPDATE SET dm = false""", userId, kinds.get(i), defaultEmail.get(i));
		}
	}

	// ─────────── 봇 초대 ───────────

	public void saveInvite(UUID userId, String serverId, String inviterDiscordId) {
		jdbc.update("""
				INSERT INTO discord_bot_invites (user_id, server_id, inviter_discord_id) VALUES (?, ?, ?)
				ON CONFLICT (user_id) DO UPDATE
				SET server_id = EXCLUDED.server_id, inviter_discord_id = EXCLUDED.inviter_discord_id, invited_at = now()""",
				userId, serverId, inviterDiscordId);
	}

	/** 봇 다시 초대 (7-13) — 인증 클랜의 클랜장 · 운영진이면 그 클랜의 디스코드 서버 */
	public Optional<String> staffClanServer(UUID clanId, UUID userId) {
		return jdbc.queryForList("""
				SELECT c.discord_server_id FROM clans c JOIN clan_members m ON m.clan_id = c.id
				WHERE c.id = ? AND c.status = 'APPROVED' AND m.user_id = ? AND m.role IN ('LEADER', 'STAFF')""",
				String.class, clanId, userId).stream().findFirst();
	}

	/** 30분 안에 봇을 초대한 서버 */
	public Optional<String> recentInvite(UUID userId) {
		return jdbc.queryForList("""
				SELECT server_id FROM discord_bot_invites WHERE user_id = ? AND invited_at > now() - interval '30 minutes'""",
				String.class, userId).stream().findFirst();
	}

	/** 서버 확인 때 "초대한 사람" 의 디스코드 id — 그 서버에 봇을 초대한 기록, 없으면 연결된 디스코드 */
	public Optional<String> inviterDiscordId(UUID userId, String serverId) {
		return jdbc.queryForList("""
				SELECT id FROM (
				    SELECT 1 AS pick, inviter_discord_id AS id FROM discord_bot_invites WHERE user_id = ? AND server_id = ?
				    UNION ALL
				    SELECT 2, provider_user_id FROM user_identities WHERE user_id = ? AND provider = 'DISCORD') x
				ORDER BY pick LIMIT 1""",
				String.class, userId, serverId, userId).stream().findFirst();
	}

}
