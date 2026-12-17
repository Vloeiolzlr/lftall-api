package com.lftall.clan;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 클랜 관리 (#21) 읽기 · 쓰기 — 설정 · 역할 · 내보내기 · 클랜장 넘기기 · 해체.
 * 클랜 · 팀 · 클랜원 조회는 ClanRepository, 가입 신청은 JoinRequestRepository.
 */
@Repository
public class ClanManageRepository {

	/** 이름 · 태그 변경 간격 — "월 1회" = 마지막 변경 후 30일 (2026-10-12 결정) */
	static final String NAME_CHANGE_EVERY = "30 days";

	/** 내가 클랜장 · 운영진인 인증 클랜 (관리 클랜은 1곳) */
	record Managed(UUID clanId, ClanRole role, UUID playerId) {
	}

	/** 클랜원 1명 (playerId 로 찾음) */
	record Target(UUID userId, ClanRole role) {
	}

	/** 관리 화면용 대기 신청 — warMatches = 클랜대전 경기 수 합계, discord = 연결된 디스코드 아이디 */
	record ManagePendingRow(UUID id, UUID playerId, String nickname, String position, String tier,
			Instant createdAt, String message, String game, int warMatches, String discord) {
	}

	private final JdbcTemplate jdbc;

	public ClanManageRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 읽기 ───────────

	public Optional<Managed> managed(UUID userId) {
		return jdbc.query("""
				SELECT m.clan_id, m.role, p.id AS player_id
				FROM clan_members m
				JOIN clans c ON c.id = m.clan_id
				JOIN player_profiles p ON p.user_id = m.user_id
				WHERE m.user_id = ? AND m.role IN ('LEADER', 'STAFF') AND c.status = 'APPROVED'
				ORDER BY m.joined_at LIMIT 1""",
				(rs, i) -> new Managed(rs.getObject("clan_id", UUID.class), ClanRole.valueOf(rs.getString("role")),
						rs.getObject("player_id", UUID.class)),
				userId).stream().findFirst();
	}

	public Optional<Target> member(UUID clanId, UUID playerId) {
		return jdbc.query("""
				SELECT m.user_id, m.role FROM clan_members m
				JOIN player_profiles p ON p.user_id = m.user_id
				WHERE m.clan_id = ? AND p.id = ?""",
				(rs, i) -> new Target(rs.getObject("user_id", UUID.class), ClanRole.valueOf(rs.getString("role"))), clanId, playerId)
			.stream().findFirst();
	}

	/** 다른 심사 중 · 인증 클랜의 클랜장 · 운영진인지 (관리 클랜 1곳 규칙) */
	public boolean staffElsewhere(UUID userId, UUID clanId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_members m JOIN clans c ON c.id = m.clan_id
				               WHERE m.user_id = ? AND m.clan_id <> ? AND m.role IN ('LEADER', 'STAFF')
				                 AND c.status IN ('PENDING', 'APPROVED'))""", Boolean.class, userId, clanId));
	}

	/** 이름 · 태그를 30일 안에 바꾼 적이 있는지 */
	public boolean nameChangedRecently(UUID clanId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT name_changed_at IS NOT NULL AND name_changed_at > now() - ?::interval
				FROM clans WHERE id = ?""", Boolean.class, NAME_CHANGE_EVERY, clanId));
	}

	/** 다른 심사 중 · 인증 클랜이 쓰는 태그 (대소문자 무시) */
	public boolean tagTakenByOther(String tag, UUID clanId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clans WHERE tag = ?::citext AND id <> ?
				                                     AND status IN ('PENDING', 'APPROVED'))""",
				Boolean.class, tag, clanId));
	}

	/** 관리 화면용 대기 신청 — 최신순. 모집 글로 들어온 신청(#23)은 팀이 없어 game 이 null */
	public List<ManagePendingRow> pending(UUID clanId) {
		return jdbc.query("""
				SELECT r.id, p.id AS player_id, p.nickname::text AS nickname, coalesce(r.position, '') AS position,
				       coalesce(r.payload ->> 'tier', '') AS tier, r.created_at, r.message, t.game,
				       (SELECT coalesce(sum(tm.matches), 0) FROM clan_team_members tm
				        WHERE tm.user_id = r.from_user_id) AS war_matches,
				       (SELECT coalesce(i.handle, i.display_name) FROM user_identities i
				        WHERE i.user_id = r.from_user_id AND i.provider = 'DISCORD') AS discord
				FROM requests r
				LEFT JOIN clan_teams t ON t.id = r.clan_team_id
				JOIN player_profiles p ON p.user_id = r.from_user_id
				WHERE r.kind = 'JOIN' AND r.to_clan_id = ? AND r.status = 'PENDING' AND r.expires_at > now()
				ORDER BY r.created_at DESC, r.id""",
				(rs, i) -> new ManagePendingRow(rs.getObject("id", UUID.class), rs.getObject("player_id", UUID.class),
						rs.getString("nickname"), rs.getString("position"), rs.getString("tier"),
						rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("message"),
						rs.getString("game"), rs.getInt("war_matches"), rs.getString("discord")),
				clanId);
	}

	// ─────────── 설정 ───────────

	/** 이름 · 태그 바꾸고 변경 시각 기록. 태그 중복은 uq_clans_tag (DuplicateKeyException) */
	public void rename(UUID clanId, String name, String tag) {
		jdbc.update("UPDATE clans SET name = ?, tag = ?, name_changed_at = now() WHERE id = ?", name, tag, clanId);
	}

	public void updateIntro(UUID clanId, String intro) {
		jdbc.update("UPDATE clans SET intro = ? WHERE id = ?", intro, clanId);
	}

	public void updateSchedule(UUID clanId, String schedule) {
		jdbc.update("UPDATE clans SET schedule = ? WHERE id = ?", schedule, clanId);
	}

	public void updateResponse(UUID clanId, String response) {
		jdbc.update("UPDATE clans SET recruit_response = ? WHERE id = ?", response, clanId);
	}

	/** 클랜원에게 보이는 디스코드 초대 링크 — null = 지움 */
	public void updateInvite(UUID clanId, String invite) {
		jdbc.update("UPDATE clans SET discord_invite = ? WHERE id = ?", invite, clanId);
	}

	/** 저장만 — 가입 신청 차단은 티어 순서표를 만들 때 (2026-10-12 결정) */
	public void updateAutoDecline(UUID clanId, boolean autoDecline) {
		jdbc.update("UPDATE clans SET auto_decline = ? WHERE id = ?", autoDecline, clanId);
	}

	/** 게임 팀 모집 설정 */
	public void updateRecruit(UUID teamId, boolean open, List<String> want, String minTier) {
		jdbc.update("UPDATE clan_teams SET recruit_open = ?, recruit_want = ?::text[], recruit_min_tier = ? WHERE id = ?",
				open, want.toArray(String[]::new), minTier, teamId);
	}

	// ─────────── 역할 · 내보내기 · 넘기기 ───────────

	public void setRole(UUID clanId, UUID userId, ClanRole role) {
		jdbc.update("UPDATE clan_members SET role = ? WHERE clan_id = ? AND user_id = ?", role.name(), clanId, userId);
	}

	/** 내보내기 — 팀장이던 팀은 클랜장에게, clan_members 를 지우면 팀 명단(clan_team_members)도 같이 빠짐 */
	public void kick(UUID clanId, UUID userId, UUID leaderUserId) {
		jdbc.update("UPDATE clan_teams SET lead_user_id = ? WHERE clan_id = ? AND lead_user_id = ?", leaderUserId,
				clanId, userId);
		jdbc.update("DELETE FROM clan_members WHERE clan_id = ? AND user_id = ?", clanId, userId);
	}

	/** 탈퇴 알림에 쓸 닉네임 (프로필이 없으면 "") */
	public String nickname(UUID userId) {
		return jdbc.queryForList("SELECT nickname::text FROM player_profiles WHERE user_id = ?", String.class, userId)
			.stream().findFirst().orElse("");
	}

	/** 클랜장 넘기기 — 나는 운영진, 상대는 클랜장 (클랜장 1명 인덱스 때문에 내 역할부터 바꿈) */
	public void transfer(UUID clanId, UUID fromUserId, UUID toUserId) {
		setRole(clanId, fromUserId, ClanRole.STAFF);
		setRole(clanId, toUserId, ClanRole.LEADER);
		jdbc.update("UPDATE clans SET leader_user_id = ? WHERE id = ?", toUserId, clanId);
	}

	// ─────────── 해체 ───────────

	/**
	 * 해체 — 클랜 · 팀 줄은 기록으로 남기고 DISBANDED. 대기 가입 신청 · 열린 모집 글은 마감,
	 * 클랜원 · 팀 명단은 지워서 다른 클랜에 바로 들어갈 수 있게. 태그 · 디스코드 서버는 부분 인덱스라 다시 쓸 수 있음
	 */
	public List<UUID> disband(UUID clanId) {
		List<UUID> closed = jdbc.queryForList("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE kind = 'JOIN' AND to_clan_id = ? AND status = 'PENDING'
				RETURNING id""", UUID.class, clanId);
		jdbc.update("UPDATE clan_recruits SET status = 'CLOSED', closed_at = now() WHERE clan_id = ? AND status = 'OPEN'", clanId);
		jdbc.update("UPDATE clan_teams SET recruit_open = false WHERE clan_id = ?", clanId);
		jdbc.update("DELETE FROM clan_members WHERE clan_id = ?", clanId);
		jdbc.update("UPDATE clans SET status = 'DISBANDED', disbanded_at = now() WHERE id = ?", clanId);
		return closed;
	}

}
