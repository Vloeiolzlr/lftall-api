package com.lftall.clan;

import static com.lftall.common.db.Jdbc.instant;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.war.WarKind;

/**
 * clans · clan_teams · clan_members · clan_team_members · clan_reviews 표 읽기 · 쓰기 (SQL 직접).
 * 가입 신청(requests 표)은 JoinRequestRepository.
 * 값은 DB 모양 그대로(게임 OW2 · 서버 KR) — 화면 표시값으로 바꾸는 건 ClanService.
 */
@Repository
public class ClanRepository {

	record ClanRow(UUID id, String tag, String name, String intro, String about, Integer foundedYear,
			String schedule, String voice, String discordServerId, String discordInvite, UUID leaderUserId,
			ClanStatus status, String recruitResponse, Instant activeAt, Instant createdAt, boolean managed,
			String externalJoinUrl, String logoUrl) {
	}

	/** 게임 팀. leadPlayerId = 팀장의 선수 프로필 id (대신 만든 클랜 팀은 null), status = PENDING · ACTIVE · MANAGED */
	record TeamRow(UUID id, UUID clanId, String game, String server, UUID leadPlayerId, int rating, String league,
			int placementPlayed, int wins, int losses, boolean recruitOpen, List<String> recruitWant,
			String recruitMinTier, TeamStatus status) {

		/** 화면에 보일 리그 — 아직 없으면 "배치 중", 대신 만든 클랜 팀은 null (#223) */
		String shownLeague() {
			if (status == TeamStatus.MANAGED) {
				return null;
			}
			return league == null ? PLACING : league;
		}
	}

	static final String PLACING = "배치 중";

	record MemberRow(UUID userId, UUID playerId, String nickname, ClanRole role, Instant joinedAt) {
	}

	record TeamMemberRow(UUID userId, String game, String position, String tier, int matches) {
	}

	/** 확정 경기 한 줄 — mineIsA = 이 클랜 팀이 a 쪽 (final_score 는 a 기준), delta 는 이 클랜 팀 쪽 */
	record MatchRow(UUID id, String game, boolean mineIsA, boolean won, String oppTag, String oppName, WarKind kind,
			Instant startsAt, String finalScore, Integer delta) {
	}

	/** 등록할 때 쓰는 클랜장 선수 정보 (대표 게임 · 포지션 · 티어) */
	record Player(UUID playerId, String nickname, String game, String position, String tier) {
	}

	private static final String CLAN_COLUMNS = """
			c.id, c.tag::text AS tag, c.name, c.intro, c.about, c.founded_year, c.schedule, c.voice,
			c.discord_server_id, c.discord_invite, c.leader_user_id, c.status, c.recruit_response,
			coalesce(c.last_active_at, c.verified_at, c.created_at) AS active_at, c.created_at, c.managed,
			c.external_join_url, c.logo_url""";

	private static final String TEAM_SELECT = """
			SELECT t.*, p.id AS lead_player_id FROM clan_teams t
			LEFT JOIN player_profiles p ON p.user_id = t.lead_user_id
			""";

	private final JdbcTemplate jdbc;

	public ClanRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 읽기 ───────────

	public Optional<ClanRow> findById(UUID id) {
		return jdbc.query("SELECT " + CLAN_COLUMNS + " FROM clans c WHERE c.id = ?", this::clan, id).stream()
			.findFirst();
	}

	/** 인증 클랜 전부 (클랜 찾기 — 지금은 전체를 받아 화면에서 거름) */
	public List<ClanRow> findApproved() {
		return jdbc.query("SELECT " + CLAN_COLUMNS + " FROM clans c WHERE c.status = 'APPROVED'", this::clan);
	}

	/** 인증 클랜들의 운영 중(ACTIVE) 팀 + 대신 만든 클랜 팀(MANAGED, #112) — 만든 순서 */
	public List<TeamRow> activeTeamsOfApproved() {
		return jdbc.query(TEAM_SELECT + """
				JOIN clans c ON c.id = t.clan_id
				WHERE c.status = 'APPROVED' AND t.status IN ('ACTIVE', 'MANAGED')
				ORDER BY t.created_at, t.id""", this::team);
	}

	/**
	 * 한 클랜의 팀 — 만든 순서 (첫 팀 = 대표 팀). 인증 클랜이면 운영 중(ACTIVE) 팀만
	 * (팀 추가 심사 중인 팀은 승인 전까지 숨김, #55). 심사 중 · 반려 클랜은 대기 팀 그대로, 대신 만든 클랜은 MANAGED 팀
	 */
	public List<TeamRow> teams(UUID clanId) {
		return jdbc.query(TEAM_SELECT + """
				JOIN clans c ON c.id = t.clan_id
				WHERE t.clan_id = ? AND (t.status IN ('ACTIVE', 'MANAGED') OR c.status <> 'APPROVED')
				ORDER BY t.created_at, t.id""", this::team, clanId);
	}

	public Map<UUID, Integer> memberCountsOfApproved() {
		Map<UUID, Integer> out = new HashMap<>();
		jdbc.query("""
				SELECT m.clan_id, count(*) AS n FROM clan_members m
				JOIN clans c ON c.id = m.clan_id WHERE c.status = 'APPROVED'
				GROUP BY m.clan_id""",
				rs -> {
					out.put(rs.getObject("clan_id", UUID.class), rs.getInt("n"));
				});
		return out;
	}

	/** 클랜원 — 클랜장 · 운영진 · 클랜원 순, 같은 역할은 먼저 들어온 순 */
	public List<MemberRow> members(UUID clanId) {
		return jdbc.query("""
				SELECT m.user_id, p.id AS player_id, p.nickname::text AS nickname, m.role, m.joined_at
				FROM clan_members m JOIN player_profiles p ON p.user_id = m.user_id
				WHERE m.clan_id = ?
				ORDER BY array_position(ARRAY['LEADER', 'STAFF', 'MEMBER'], m.role), m.joined_at""",
				(rs, i) -> new MemberRow(rs.getObject("user_id", UUID.class), rs.getObject("player_id", UUID.class),
						rs.getString("nickname"), ClanRole.valueOf(rs.getString("role")), instant(rs, "joined_at")),
				clanId);
	}

	/** 팀 명단 — teams() 와 같은 기준 (인증 클랜이면 심사 중인 팀 명단은 숨김) */
	public List<TeamMemberRow> teamMembers(UUID clanId) {
		return jdbc.query("""
				SELECT tm.user_id, tm.game, tm.position, tm.tier, tm.matches FROM clan_team_members tm
				JOIN clan_teams t ON t.id = tm.team_id JOIN clans c ON c.id = t.clan_id
				WHERE tm.clan_id = ? AND (t.status = 'ACTIVE' OR c.status <> 'APPROVED')""",
				(rs, i) -> new TeamMemberRow(rs.getObject("user_id", UUID.class), rs.getString("game"),
						rs.getString("position"), rs.getString("tier"), rs.getInt("matches")),
				clanId);
	}

	/** 확정된 클랜대전 — 게임 팀마다 최근 경기 perTeam 개씩, 전체는 최근 경기 순 (7-13) */
	public List<MatchRow> matches(UUID clanId, int perTeam) {
		return jdbc.query("""
				SELECT * FROM (
				    SELECT w.id, t.game, w.team_a_id = t.id AS mine_is_a, w.winner_team_id = t.id AS won,
				           oc.tag::text AS opp_tag, oc.name AS opp_name, w.kind, w.starts_at, w.final_score,
				           CASE WHEN w.team_a_id = t.id THEN w.a_delta ELSE w.b_delta END AS delta,
				           row_number() OVER (PARTITION BY t.id ORDER BY w.starts_at DESC, w.id DESC) AS rn
				    FROM clan_teams t
				    JOIN clan_wars w ON (w.team_a_id = t.id OR w.team_b_id = t.id) AND w.state = 'DONE'
				    JOIN clan_teams o ON o.id = CASE WHEN w.team_a_id = t.id THEN w.team_b_id ELSE w.team_a_id END
				    JOIN clans oc ON oc.id = o.clan_id
				    WHERE t.clan_id = ?) x
				WHERE rn <= ?
				ORDER BY starts_at DESC, id DESC""",
				(rs, i) -> new MatchRow(rs.getObject("id", UUID.class), rs.getString("game"),
						rs.getBoolean("mine_is_a"), rs.getBoolean("won"), rs.getString("opp_tag"),
						rs.getString("opp_name"), WarKind.valueOf(rs.getString("kind")), instant(rs, "starts_at"),
						rs.getString("final_score"), rs.getObject("delta", Integer.class)),
				clanId, perTeam);
	}

	/** 이 클랜에서 내 역할 (LEADER · STAFF · MEMBER), 클랜원이 아니면 빈 값 */
	public Optional<ClanRole> roleOf(UUID clanId, UUID userId) {
		return jdbc.queryForList("SELECT role FROM clan_members WHERE clan_id = ? AND user_id = ?", String.class,
				clanId, userId).stream().map(ClanRole::valueOf).findFirst();
	}

	/** 심사 중 · 인증 클랜의 클랜장이나 운영진인지 */
	public boolean isClanStaff(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_members m JOIN clans c ON c.id = m.clan_id
				               WHERE m.user_id = ? AND m.role IN ('LEADER', 'STAFF')
				                 AND c.status IN ('PENDING', 'APPROVED'))""", Boolean.class, userId));
	}

	/** 이미 이 게임 팀에 속한 클랜이 있는지 (게임마다 클랜 1곳) */
	public boolean inClanGame(UUID userId, String game) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_team_members WHERE user_id = ? AND game = ?)", Boolean.class,
				userId, game));
	}

	/** 심사 중 · 인증 클랜이 이미 쓰는 태그 (대소문자 무시 — citext). 대신 만든 클랜은 찜하지 않음 (#112) */
	public boolean tagTaken(String tag) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clans
				               WHERE tag = ?::citext AND status IN ('PENDING', 'APPROVED') AND NOT managed)""",
				Boolean.class, tag));
	}

	public boolean discordTaken(String serverId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clans
				               WHERE discord_server_id = ? AND status IN ('PENDING', 'APPROVED') AND NOT managed)""",
				Boolean.class, serverId));
	}

	/** 재제출 불가로 반려된 디스코드 서버 (같은 서버로 다시 신청 못 함) */
	public boolean discordBlocked(String serverId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_reviews r JOIN clans c ON c.id = r.clan_id
				               WHERE c.discord_server_id = ? AND r.status = 'REJECTED'
				                 AND r.allow_resubmit IS FALSE)""", Boolean.class, serverId));
	}

	public Optional<Player> player(UUID userId) {
		return jdbc.query("""
				SELECT id, nickname::text AS nickname, game, position, current_tier, tier_division
				FROM player_profiles WHERE user_id = ?""",
				(rs, i) -> {
					String tier = rs.getString("current_tier");
					String division = rs.getString("tier_division");
					if (tier != null && division != null && !division.isBlank()) {
						tier = tier + " " + division;
					}
					return new Player(rs.getObject("id", UUID.class), rs.getString("nickname"), rs.getString("game"),
							rs.getString("position"), tier);
				},
				userId).stream().findFirst();
	}

	/** 클랜 프로필로 보낸 내 가입 신청이 대기 중인지 (48시간 기한 안) */
	public boolean joinPending(UUID clanId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM requests
				               WHERE kind = 'JOIN' AND to_clan_id = ? AND from_user_id = ? AND status = 'PENDING'
				                 AND expires_at > now())""",
				Boolean.class, clanId, userId));
	}

	/** 열려 있는 클랜원 모집 글 (숨긴 글 빼고, 최근 것) */
	public Optional<UUID> openRecruitId(UUID clanId) {
		return jdbc.queryForList("""
				SELECT id FROM clan_recruits
				WHERE clan_id = ? AND status = 'OPEN' AND hidden_at IS NULL AND deleted_at IS NULL
				  AND (closes_at IS NULL OR closes_at > now())
				ORDER BY posted_at DESC LIMIT 1""", UUID.class, clanId).stream().findFirst();
	}

	// ─────────── 쓰기 (등록 · 가입) ───────────

	/** 클랜 1줄 (PENDING). 태그 · 디스코드 중복은 uq_clans_tag · uq_clans_discord 에 걸림 (DuplicateKeyException) */
	public UUID insertClan(String tag, String name, String intro, String discordServerId, UUID leaderUserId,
			String logoUrl) {
		return jdbc.queryForObject("""
				INSERT INTO clans (tag, name, intro, discord_server_id, leader_user_id, logo_url)
				VALUES (?, ?, ?, ?, ?, ?) RETURNING id""", UUID.class, tag, name, intro, discordServerId,
				leaderUserId, logoUrl);
	}

	/** 로고 바꾸기 (#118) — null = 지움 */
	public void updateLogo(UUID clanId, String logoUrl) {
		jdbc.update("UPDATE clans SET logo_url = ? WHERE id = ?", logoUrl, clanId);
	}

	/** 이 회원이 이 용도로 올린 공개 파일인지 (로고 확인) */
	public boolean ownsPublicUpload(UUID userId, String purpose, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = ? AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, purpose, storageKey));
	}

	public void insertMember(UUID clanId, UUID userId, ClanRole role) {
		jdbc.update("INSERT INTO clan_members (clan_id, user_id, role) VALUES (?, ?, ?)", clanId, userId, role.name());
	}

	/** 클랜원 1줄 (가입 승인) — 이미 클랜원이면(다른 팀) 그대로 둠 */
	public void addMember(UUID clanId, UUID userId) {
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id, role) VALUES (?, ?, 'MEMBER')
				ON CONFLICT (clan_id, user_id) DO NOTHING""", clanId, userId);
	}

	/** 게임 팀 1줄 (PENDING — 승인되면 ACTIVE) */
	public UUID insertTeam(UUID clanId, String game, String server, UUID leadUserId) {
		return jdbc.queryForObject("""
				INSERT INTO clan_teams (clan_id, game, server, lead_user_id)
				VALUES (?, ?, ?, ?) RETURNING id""", UUID.class, clanId, game, server, leadUserId);
	}

	/** 팀 명단 1줄. 같은 게임의 다른 클랜에 이미 있으면 (game, user_id) UNIQUE 에 걸림 */
	public void insertTeamMember(UUID teamId, UUID clanId, String game, UUID userId, String position, String tier) {
		jdbc.update("""
				INSERT INTO clan_team_members (team_id, clan_id, game, user_id, position, tier)
				VALUES (?, ?, ?, ?, ?, ?)""", teamId, clanId, game, userId, position, tier);
	}

	/** 관리자 심사 1건 (NEW). teams = ClanTeamApplication[] · discordCheck = 봇 확인 결과 사본 */
	public void insertReview(UUID clanId, String teamsJson, String discordCheckJson, UUID applicantUserId) {
		insertReview(clanId, ClanReviewKind.NEW, teamsJson, discordCheckJson, applicantUserId);
	}

	/** 관리자 심사 1건 — kind NEW (새 클랜) · ADD_TEAM (게임 팀 추가, #55). 클랜마다 대기 심사는 1건 */
	public void insertReview(UUID clanId, ClanReviewKind kind, String teamsJson, String discordCheckJson,
			UUID applicantUserId) {
		jdbc.update("""
				INSERT INTO clan_reviews (clan_id, kind, teams, discord_check, applicant_user_id)
				VALUES (?, ?, ?::jsonb, ?::jsonb, ?)""", clanId, kind.name(), teamsJson, discordCheckJson, applicantUserId);
	}

	/** 대기 중인 심사가 있는지 (새 클랜 · 팀 추가 둘 다) */
	public boolean reviewPending(UUID clanId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_reviews WHERE clan_id = ? AND status = 'PENDING')", Boolean.class,
				clanId));
	}

	/** 이 게임 팀이 이미 있는지 — 운영 중 · 심사 중 둘 다 */
	public boolean hasTeam(UUID clanId, String game) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_teams WHERE clan_id = ? AND game = ?)", Boolean.class, clanId,
				game));
	}

	// ─────────── 대신 만든 클랜 (#112) ───────────

	/** 대신 만든 클랜 1줄 — 클랜장 · 디스코드 서버 없이 바로 APPROVED (인증 표시는 verified_at 이 없어서 안 붙음) */
	public UUID insertManagedClan(String tag, String name, String intro, String externalJoinUrl, String logoUrl) {
		return jdbc.queryForObject("""
				INSERT INTO clans (tag, name, intro, managed, external_join_url, logo_url, status)
				VALUES (?, ?, ?, true, ?, ?, 'APPROVED') RETURNING id""", UUID.class, tag, name, intro, externalJoinUrl,
				logoUrl);
	}

	public void updateManagedClan(UUID clanId, String tag, String name, String intro, String externalJoinUrl,
			String logoUrl) {
		jdbc.update("""
				UPDATE clans SET tag = ?, name = ?, intro = ?, external_join_url = ?, logo_url = ?
				WHERE id = ? AND managed""", tag, name, intro, externalJoinUrl, logoUrl, clanId);
	}

	/** 게임 팀을 통째로 바꿈 — MANAGED 팀은 명단 · 대전이 없어서 지우고 다시 넣어도 됨 */
	public void replaceManagedTeams(UUID clanId, List<String[]> gameServers) {
		jdbc.update("DELETE FROM clan_teams WHERE clan_id = ? AND status = 'MANAGED'", clanId);
		for (String[] gs : gameServers) {
			jdbc.update("""
					INSERT INTO clan_teams (clan_id, game, server, status) VALUES (?, ?, ?, 'MANAGED')""",
					clanId, gs[0], gs[1]);
		}
	}

	/** 대신 만든 클랜 전부 — 최근 만든 순 */
	public List<ClanRow> findManaged() {
		return jdbc.query("SELECT " + CLAN_COLUMNS
				+ " FROM clans c WHERE c.managed ORDER BY c.created_at DESC, c.id DESC", this::clan);
	}

	// ─────────── 안쪽 ───────────

	private ClanRow clan(ResultSet rs, int i) throws SQLException {
		return new ClanRow(rs.getObject("id", UUID.class), rs.getString("tag"), rs.getString("name"),
				rs.getString("intro"), rs.getString("about"), (Integer) rs.getObject("founded_year", Integer.class),
				rs.getString("schedule"), rs.getString("voice"), rs.getString("discord_server_id"),
				rs.getString("discord_invite"), rs.getObject("leader_user_id", UUID.class), ClanStatus.valueOf(rs.getString("status")),
				rs.getString("recruit_response"), instant(rs, "active_at"), instant(rs, "created_at"),
				rs.getBoolean("managed"), rs.getString("external_join_url"), rs.getString("logo_url"));
	}

	private TeamRow team(ResultSet rs, int i) throws SQLException {
		return new TeamRow(rs.getObject("id", UUID.class), rs.getObject("clan_id", UUID.class), rs.getString("game"),
				rs.getString("server"), rs.getObject("lead_player_id", UUID.class), rs.getInt("rating"),
				rs.getString("league"), rs.getInt("placement_played"), rs.getInt("wins"), rs.getInt("losses"),
				rs.getBoolean("recruit_open"), Arrays.asList((String[]) rs.getArray("recruit_want").getArray()),
				rs.getString("recruit_min_tier"), TeamStatus.valueOf(rs.getString("status")));
	}

}
