package com.lftall.board;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 대전 게시판 = board_posts 표 + 신청은 requests 표 (kind MATCH · MERC · OFFER, board_post_id).
 * - 상대 구함(MATCH) 신청: 신청 팀(from_team_id) → 글쓴 클랜(to_clan_id), kind MATCH
 * - 용병 구함(MERC_WANTED) 신청: 선수 → 글쓴 클랜, kind MERC
 * - 용병 지원(MERC_OFFER) 제안: 클랜 팀(from_team_id) → 글쓴 선수(to_user_id), kind OFFER
 * 글마다 대기 신청은 사람 하나 · 팀 하나 (uq_requests_board_user · uq_requests_board_team).
 * 신청은 48시간 또는 경기 시각 중 빠른 쪽까지 답이 없으면 CLOSED (BoardJob)
 */
@Repository
public class BoardRepository {

	/** 글 한 개 + 글쓴 팀 · 클랜 · 선수 정보 (선수 글이면 팀 칸은 null) */
	record PostRow(UUID id, String kind, String game, String server, String league, UUID authorUserId, UUID teamId,
			String title, List<String> positions, Instant startsAt, String format, String body, String roster,
			String minTier, String mercTier, BoardStatus status, UUID clanId, String clanName, String clanTag,
			String nickname, int warMatches, UUID profileId) {

		boolean open(Instant now) {
			return status == BoardStatus.OPEN && startsAt.isAfter(now);
		}
	}

	/** 운영 중 게임 팀 + 클랜 (인증 클랜만) */
	record TeamRow(UUID id, UUID clanId, String tag, String clanName, String game, String server, int rating,
			String league) {
	}

	/** 선수 프로필 중 게시판에 쓰는 것 — subTiers 는 [{position, tier, division?}] JSON */
	record ProfileRow(String nickname, String game, String region, String position, String tier, String division,
			String subTiers) {
	}

	/** 내 대기 신청 */
	record RequestRow(UUID id, UUID fromTeamId) {
	}

	private static final String POST_SELECT = """
			SELECT b.*, c.id AS clan_id, c.name AS clan_name, c.tag::text AS clan_tag, p.nickname::text AS nickname,
			       p.id AS profile_id,
			       CASE WHEN b.clan_team_id IS NULL
			            THEN (SELECT coalesce(sum(tm.matches), 0) FROM clan_team_members tm WHERE tm.user_id = b.author_user_id)
			            ELSE 0 END AS war_matches
			FROM board_posts b
			LEFT JOIN clan_teams t ON t.id = b.clan_team_id
			LEFT JOIN clans c ON c.id = t.clan_id
			LEFT JOIN player_profiles p ON p.user_id = b.author_user_id
			""";

	private static final String TEAM_SELECT = """
			SELECT t.id, t.clan_id, c.tag::text AS tag, c.name AS clan_name, t.game, t.server, t.rating, t.league
			FROM clan_teams t JOIN clans c ON c.id = t.clan_id
			""";

	private final JdbcTemplate jdbc;

	public BoardRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 글 ───────────

	/** 경기 시각이 안 지난 열린 글 — 경기 시각 순. game · server 는 코드, null 이면 전체 */
	public List<PostRow> list(String game, String server) {
		return jdbc.query(POST_SELECT + """
				WHERE b.status = 'OPEN' AND b.starts_at > now()
				  AND (?::text IS NULL OR b.game = ?) AND (?::text IS NULL OR b.server = ?)
				ORDER BY b.starts_at, b.id LIMIT 200""", this::post, game, game, server, server);
	}

	public Optional<PostRow> find(UUID id) {
		return jdbc.query(POST_SELECT + "WHERE b.id = ?", this::post, id).stream().findFirst();
	}

	/** 수정 · 마감 · 신청이 겹치지 않게 글을 잠금 */
	public void lock(UUID id) {
		jdbc.queryForList("SELECT id FROM board_posts WHERE id = ? FOR UPDATE", UUID.class, id);
	}

	public UUID insert(String kind, String game, String server, String league, UUID authorUserId, UUID teamId,
			String title, List<String> positions, Instant startsAt, String format, String body, String rosterJson,
			String minTier, String mercTierJson) {
		return jdbc.queryForObject("""
				INSERT INTO board_posts (kind, game, server, league, author_user_id, clan_team_id, title, positions,
				                         starts_at, format, body, roster, min_tier, merc_tier)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?::text[], ?, ?, ?, ?::jsonb, ?, ?::jsonb)
				RETURNING id""", UUID.class, kind, game, server, league, authorUserId, teamId, title,
				positions.toArray(String[]::new), ts(startsAt), format, body, rosterJson, minTier, mercTierJson);
	}

	/** 수정 — 종류 · 게임 · 서버 · 글쓴이는 그대로 */
	public void update(UUID id, String league, String title, List<String> positions, Instant startsAt, String format,
			String body, String rosterJson, String minTier, String mercTierJson) {
		jdbc.update("""
				UPDATE board_posts SET league = ?, title = ?, positions = ?::text[], starts_at = ?, format = ?, body = ?,
				       roster = ?::jsonb, min_tier = ?, merc_tier = ?::jsonb
				WHERE id = ?""", league, title, positions.toArray(String[]::new), ts(startsAt), format, body,
				rosterJson, minTier, mercTierJson, id);
	}

	/** 마감 + 받은 대기 신청 CLOSED. 마감된 신청 id (알림용) */
	public List<UUID> close(UUID id) {
		jdbc.update("UPDATE board_posts SET status = 'CLOSED', closed_at = now() WHERE id = ?", id);
		return jdbc.queryForList("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE board_post_id = ? AND status = 'PENDING'
				RETURNING id""", UUID.class, id);
	}

	/** 경기 시각이 지난 열린 글의 대기 신청 → CLOSED. 마감된 신청 id (closePastPosts 보다 먼저) */
	public List<UUID> closePastRequests() {
		return jdbc.queryForList("""
				UPDATE requests r SET status = 'CLOSED', decided_at = now(), from_unread = true
				FROM board_posts b
				WHERE r.board_post_id = b.id AND r.status = 'PENDING' AND b.status = 'OPEN' AND b.starts_at <= now()
				RETURNING r.id""", UUID.class);
	}

	/** 경기 시각이 지난 열린 글 → CLOSED. 내린 글 수 */
	public int closePastPosts() {
		return jdbc.update("""
				UPDATE board_posts SET status = 'CLOSED', closed_at = now()
				WHERE status = 'OPEN' AND starts_at <= now()""");
	}

	/** 팀의 열린 글 수 (경기 시각 안 지난 것) */
	public int openByTeam(UUID teamId) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM board_posts WHERE clan_team_id = ? AND status = 'OPEN' AND starts_at > now()""",
				Integer.class, teamId);
	}

	/** 선수의 열린 용병 지원 글 수 */
	public int openOffers(UUID userId) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM board_posts
				WHERE author_user_id = ? AND kind = 'MERC_OFFER' AND status = 'OPEN' AND starts_at > now()""",
				Integer.class, userId);
	}

	// ─────────── 신청 ───────────

	/**
	 * 신청 1건 (PENDING). 기한 = 48시간 뒤, 경기 시각이 더 빠르면 그때. 기한이 지났는데 아직 정리 안 된
	 * 같은 글의 내 신청은 먼저 CLOSED 로 바꿔 둠. payload 는 신청 시점 사본 (JSON)
	 */
	public UUID insertRequest(String kind, UUID postId, UUID fromUserId, UUID fromTeamId, UUID toUserId,
			UUID toClanId, String position, String message, String payloadJson, Instant startsAt) {
		jdbc.update("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE board_post_id = ? AND status = 'PENDING' AND expires_at <= now()
				  AND (from_user_id = ? OR from_team_id = ?)""", postId, fromUserId, fromTeamId);
		return jdbc.queryForObject("""
				INSERT INTO requests (kind, from_user_id, from_team_id, to_user_id, to_clan_id, board_post_id, position,
				                      message, payload, expires_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, least(now() + interval '48 hours', ?))
				RETURNING id""", UUID.class, kind, fromUserId, fromTeamId, toUserId, toClanId, postId, position,
				message, payloadJson, ts(startsAt));
	}

	/** 이 글에 내가(또는 내 팀이) 보낸 대기 신청 (기한 안) */
	public Optional<RequestRow> pending(UUID postId, UUID userId, UUID teamId) {
		return jdbc.query("""
				SELECT id, from_team_id FROM requests
				WHERE board_post_id = ? AND status = 'PENDING' AND expires_at > now()
				  AND (from_user_id = ? OR (?::uuid IS NOT NULL AND from_team_id = ?))
				LIMIT 1""", (rs, i) -> new RequestRow(rs.getObject("id", UUID.class),
				rs.getObject("from_team_id", UUID.class)), postId, userId, teamId, teamId).stream().findFirst();
	}

	public void cancelRequest(UUID id) {
		jdbc.update("""
				UPDATE requests SET status = 'CANCELED', decided_at = now(), to_unread = false
				WHERE id = ? AND status = 'PENDING'""", id);
	}

	/** 기한(48시간 · 경기 시각)이 지난 게시판 대기 신청 → CLOSED. 마감된 신청 id */
	public List<UUID> closeExpiredRequests() {
		return jdbc.queryForList("""
				UPDATE requests SET status = 'CLOSED', decided_at = now(), from_unread = true
				WHERE kind IN ('MATCH', 'MERC', 'OFFER') AND status = 'PENDING' AND expires_at <= now()
				RETURNING id""", UUID.class);
	}

	// ─────────── 팀 · 클랜 ───────────

	/** 내가 다룰 수 있는 그 게임 팀: 인증 클랜의 운영 중 팀이고, 클랜장 · 운영진이거나 그 팀 팀장 */
	public Optional<TeamRow> managedTeam(UUID userId, String game) {
		return jdbc.query(TEAM_SELECT + """
				LEFT JOIN clan_members m ON m.clan_id = t.clan_id AND m.user_id = ?
				WHERE t.game = ? AND t.status = 'ACTIVE' AND c.status = 'APPROVED'
				  AND (t.lead_user_id = ? OR m.role IN ('LEADER', 'STAFF'))
				ORDER BY t.created_at, t.id LIMIT 1""", this::teamRow, userId, game, userId).stream().findFirst();
	}

	/** 내가 다룰 수 있는 팀 전부 (게임마다 하나, 만든 순서) */
	public List<TeamRow> managedTeams(UUID userId) {
		return jdbc.query(TEAM_SELECT + """
				LEFT JOIN clan_members m ON m.clan_id = t.clan_id AND m.user_id = ?
				WHERE t.status = 'ACTIVE' AND c.status = 'APPROVED'
				  AND (t.lead_user_id = ? OR m.role IN ('LEADER', 'STAFF'))
				ORDER BY t.created_at, t.id""", this::teamRow, userId, userId);
	}

	public Optional<TeamRow> team(UUID id) {
		return jdbc.query(TEAM_SELECT + "WHERE t.id = ?", this::teamRow, id).stream().findFirst();
	}

	/** 같은 게임 · 서버 · 리그의 운영 중 팀 중 레이팅 순위 [rank, size]. 배치 중이면 [0, 0] */
	public int[] rank(TeamRow t) {
		if (t.league() == null) {
			return new int[] { 0, 0 };
		}
		return jdbc.queryForObject("""
				SELECT count(*) FILTER (WHERE x.rating > ?) + 1 AS rank, count(*) AS size
				FROM clan_teams x JOIN clans c ON c.id = x.clan_id
				WHERE x.game = ? AND x.server = ? AND x.league = ? AND x.status = 'ACTIVE' AND c.status = 'APPROVED'""",
				(rs, i) -> new int[] { rs.getInt("rank"), rs.getInt("size") }, t.rating(), t.game(), t.server(),
				t.league());
	}

	/** 팀 명단 [닉네임, 포지션, 티어 + 단계] — 들어온 순서 */
	public List<List<String>> roster(UUID teamId) {
		return jdbc.query("""
				SELECT p.nickname::text AS nickname, tm.position,
				       btrim(tm.tier || ' ' || coalesce(tm.tier_division, '')) AS tier
				FROM clan_team_members tm JOIN player_profiles p ON p.user_id = tm.user_id
				WHERE tm.team_id = ? ORDER BY tm.joined_at, p.nickname""",
				(rs, i) -> List.of(rs.getString("nickname"), str(rs, "position"), str(rs, "tier")), teamId);
	}

	/** 그 클랜 클랜원인지 */
	public boolean inClan(UUID clanId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_members WHERE clan_id = ? AND user_id = ?)", Boolean.class, clanId,
				userId));
	}

	/** 그 게임 클랜 명단에 있는지 (어느 클랜이든) */
	public boolean inClanGame(UUID userId, String game) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clan_team_members WHERE user_id = ? AND game = ?)", Boolean.class,
				userId, game));
	}

	/** 그 게임 팀이 있는 클랜의 클랜원인지 (팀은 있지만 권한이 없는 경우 403 을 가름) */
	public boolean memberOfClanWithGame(UUID userId, String game) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_members m JOIN clan_teams t ON t.clan_id = m.clan_id
				               WHERE m.user_id = ? AND t.game = ?)""", Boolean.class, userId, game));
	}

	// ─────────── 선수 ───────────

	public Optional<ProfileRow> profile(UUID userId) {
		return jdbc.query("""
				SELECT nickname::text AS nickname, game, region, position, current_tier, tier_division, sub_tiers::text AS sub_tiers
				FROM player_profiles WHERE user_id = ?""",
				(rs, i) -> new ProfileRow(rs.getString("nickname"), rs.getString("game"), rs.getString("region"),
						rs.getString("position"), rs.getString("current_tier"), rs.getString("tier_division"),
						rs.getString("sub_tiers")),
				userId).stream().findFirst();
	}

	public boolean discordLinked(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM user_identities WHERE user_id = ? AND provider = 'DISCORD')",
				Boolean.class, userId));
	}

	public String timezone(UUID userId) {
		return jdbc.queryForObject("SELECT timezone FROM users WHERE id = ?", String.class, userId);
	}

	// ─────────── 안쪽 ───────────

	private PostRow post(ResultSet rs, int i) throws SQLException {
		var positions = rs.getArray("positions");
		return new PostRow(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("game"),
				rs.getString("server"), rs.getString("league"), rs.getObject("author_user_id", UUID.class),
				rs.getObject("clan_team_id", UUID.class), rs.getString("title"),
				positions == null ? List.of() : Arrays.asList((String[]) positions.getArray()),
				instant(rs, "starts_at"), rs.getString("format"), rs.getString("body"), rs.getString("roster"),
				rs.getString("min_tier"), rs.getString("merc_tier"), BoardStatus.valueOf(rs.getString("status")),
				rs.getObject("clan_id", UUID.class), rs.getString("clan_name"), rs.getString("clan_tag"),
				rs.getString("nickname"), rs.getInt("war_matches"), rs.getObject("profile_id", UUID.class));
	}

	private TeamRow teamRow(ResultSet rs, int i) throws SQLException {
		return new TeamRow(rs.getObject("id", UUID.class), rs.getObject("clan_id", UUID.class), rs.getString("tag"),
				rs.getString("clan_name"), rs.getString("game"), rs.getString("server"), rs.getInt("rating"),
				rs.getString("league"));
	}

	private static String str(ResultSet rs, String column) throws SQLException {
		String v = rs.getString(column);
		return v == null ? "" : v;
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

	private static OffsetDateTime ts(Instant at) {
		return at == null ? null : at.atOffset(ZoneOffset.UTC);
	}

}
