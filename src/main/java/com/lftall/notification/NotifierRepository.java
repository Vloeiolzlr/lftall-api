package com.lftall.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 알림 문구 · 받는 사람을 만들 재료 (읽기만). 신청 · 클랜대전 · 지원 한 건을 이름 · 제목과 함께 읽음
 */
@Repository
public class NotifierRepository {

	/**
	 * 신청 한 건 (requests). post* = 게시판 글, to* = 받는 클랜 (상대 구함 · 용병 구함이면 글쓴 클랜),
	 * from* = 보낸 팀의 클랜 (상대 구함 · 용병 지원 신청), joinGame · recruitTitle = 가입 신청
	 */
	public record RequestCtx(UUID id, String kind, UUID fromUserId, UUID toUserId, UUID toClanId, String position,
			String tier, String league, boolean promo, String postTitle, Instant startsAt, String format,
			UUID postLeadUserId, String fromNickname, String authorNickname, String fromClanTag, String fromClanName,
			String toClanTag, String toClanName, String joinGame, String recruitTitle, String fromDiscord,
			String toClanServerId, String toClanInvite) {
	}

	/** 클랜대전 한 쪽 팀 */
	public record WarTeam(UUID id, UUID clanId, String tag, String clanName, String report, Integer delta) {
	}

	/** 클랜대전 한 건 — finalScore 는 a 기준 */
	public record WarCtx(UUID id, Instant startsAt, String format, String finalScore, WarTeam a, WarTeam b) {

		public WarTeam team(UUID teamId) {
			return a.id().equals(teamId) ? a : b;
		}

		public WarTeam other(UUID teamId) {
			return a.id().equals(teamId) ? b : a;
		}
	}

	/** 지원 한 건 — snapshot 의 닉네임 · 포지션 · 티어 */
	public record ApplicationCtx(UUID id, UUID postingId, String postingTitle, UUID orgOwnerUserId, String orgName,
			UUID playerUserId, String nickname, String position, String tier, String contactEmail) {
	}

	private final JdbcTemplate jdbc;

	public NotifierRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 신청 ───────────

	public Optional<RequestCtx> request(UUID id) {
		return requests(List.of(id)).stream().findFirst();
	}

	public List<RequestCtx> requests(Collection<UUID> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT r.id, r.kind, r.from_user_id, r.to_user_id, r.to_clan_id, r.position,
				       r.payload ->> 'tier' AS tier, r.payload ->> 'league' AS league,
				       coalesce((r.payload ->> 'promo')::boolean, false) AS promo,
				       b.title AS post_title, b.starts_at, b.format, bt.lead_user_id AS post_lead,
				       fp.nickname::text AS from_nickname, ap.nickname::text AS author_nickname,
				       fc.tag::text AS from_tag, fc.name AS from_clan,
				       tc.tag::text AS to_tag, tc.name AS to_clan,
				       jt.game AS join_game, rc.title AS recruit_title,
				       (SELECT handle FROM user_identities WHERE user_id = r.from_user_id AND provider = 'DISCORD') AS from_discord,
				       tc.discord_server_id AS to_server, tc.discord_invite AS to_invite
				FROM requests r
				LEFT JOIN board_posts b ON b.id = r.board_post_id
				LEFT JOIN clan_teams bt ON bt.id = b.clan_team_id
				LEFT JOIN clan_teams ft ON ft.id = r.from_team_id
				LEFT JOIN clans fc ON fc.id = ft.clan_id
				LEFT JOIN clans tc ON tc.id = r.to_clan_id
				LEFT JOIN clan_teams jt ON jt.id = r.clan_team_id
				LEFT JOIN clan_recruits rc ON rc.id = r.recruit_id
				LEFT JOIN player_profiles fp ON fp.user_id = r.from_user_id
				LEFT JOIN player_profiles ap ON ap.user_id = b.author_user_id
				WHERE r.id = ANY (?::uuid[])
				ORDER BY r.created_at, r.id""", this::requestRow, (Object) strings(ids));
	}

	/** 이 글에 대기 중인 신청 id (기한 안) — 글 수정 알림 */
	public List<UUID> pendingForPost(UUID postId) {
		return jdbc.queryForList("""
				SELECT id FROM requests WHERE board_post_id = ? AND status = 'PENDING' AND expires_at > now()""",
				UUID.class, postId);
	}

	// ─────────── 받는 사람 ───────────

	/** 클랜장 · 운영진 */
	public List<UUID> clanStaff(UUID clanId) {
		if (clanId == null) {
			return List.of();
		}
		return jdbc.queryForList("SELECT user_id FROM clan_members WHERE clan_id = ? AND role IN ('LEADER', 'STAFF')",
				UUID.class, clanId);
	}

	/** 팀을 다루는 사람 = 그 클랜 클랜장 · 운영진 + 팀장 */
	public List<UUID> teamStaff(UUID teamId) {
		return jdbc.queryForList("""
				SELECT m.user_id FROM clan_teams t JOIN clan_members m ON m.clan_id = t.clan_id
				WHERE t.id = ? AND m.role IN ('LEADER', 'STAFF')
				UNION
				SELECT lead_user_id FROM clan_teams WHERE id = ?""", UUID.class, teamId, teamId);
	}

	// ─────────── 클랜대전 ───────────

	public Optional<WarCtx> war(UUID id) {
		return jdbc.query("""
				SELECT w.id, w.starts_at, w.format, w.final_score,
				       w.team_a_id, ta.clan_id AS a_clan, ca.tag::text AS a_tag, ca.name AS a_name, w.a_report, w.a_delta,
				       w.team_b_id, tb.clan_id AS b_clan, cb.tag::text AS b_tag, cb.name AS b_name, w.b_report, w.b_delta
				FROM clan_wars w
				JOIN clan_teams ta ON ta.id = w.team_a_id JOIN clans ca ON ca.id = ta.clan_id
				JOIN clan_teams tb ON tb.id = w.team_b_id JOIN clans cb ON cb.id = tb.clan_id
				WHERE w.id = ?""",
				(rs, i) -> new WarCtx(rs.getObject("id", UUID.class), instant(rs, "starts_at"), rs.getString("format"),
						rs.getString("final_score"),
						new WarTeam(rs.getObject("team_a_id", UUID.class), rs.getObject("a_clan", UUID.class),
								rs.getString("a_tag"), rs.getString("a_name"), rs.getString("a_report"),
								rs.getObject("a_delta", Integer.class)),
						new WarTeam(rs.getObject("team_b_id", UUID.class), rs.getObject("b_clan", UUID.class),
								rs.getString("b_tag"), rs.getString("b_name"), rs.getString("b_report"),
								rs.getObject("b_delta", Integer.class))),
				id).stream().findFirst();
	}

	// ─────────── 지원 ───────────

	/** 공고 제목 · 구단 계정 · 연락 이메일 (#181 검토 안 한 지원 알림) */
	public record PostingOwner(String title, UUID ownerUserId, String contactEmail) {
	}

	public Optional<PostingOwner> postingOwner(UUID postingId) {
		return jdbc.query("""
				SELECT p.title, o.owner_user_id, p.contact_email
				FROM postings p JOIN orgs o ON o.id = p.org_id WHERE p.id = ?""",
				(rs, i) -> new PostingOwner(rs.getString("title"), rs.getObject("owner_user_id", UUID.class),
						rs.getString("contact_email")),
				postingId).stream().findFirst();
	}

	public Optional<ApplicationCtx> application(UUID id) {
		return jdbc.query("""
				SELECT a.id, p.id AS posting_id, p.title, o.owner_user_id, o.name AS org_name, a.player_user_id,
				       a.snapshot ->> 'nickname' AS nickname,
				       coalesce(a.snapshot ->> 'appliedPosition', a.snapshot ->> 'position') AS position,
				       a.snapshot ->> 'currentTier' AS tier, p.contact_email
				FROM applications a JOIN postings p ON p.id = a.posting_id JOIN orgs o ON o.id = p.org_id
				WHERE a.id = ?""",
				(rs, i) -> new ApplicationCtx(rs.getObject("id", UUID.class), rs.getObject("posting_id", UUID.class),
						rs.getString("title"), rs.getObject("owner_user_id", UUID.class), rs.getString("org_name"),
						rs.getObject("player_user_id", UUID.class), rs.getString("nickname"),
						rs.getString("position"), rs.getString("tier"), rs.getString("contact_email")),
				id).stream().findFirst();
	}

	// ─────────── 안쪽 ───────────

	private RequestCtx requestRow(ResultSet rs, int i) throws SQLException {
		return new RequestCtx(rs.getObject("id", UUID.class), rs.getString("kind"),
				rs.getObject("from_user_id", UUID.class), rs.getObject("to_user_id", UUID.class),
				rs.getObject("to_clan_id", UUID.class), rs.getString("position"), rs.getString("tier"),
				rs.getString("league"), rs.getBoolean("promo"), rs.getString("post_title"), instant(rs, "starts_at"),
				rs.getString("format"), rs.getObject("post_lead", UUID.class), rs.getString("from_nickname"),
				rs.getString("author_nickname"), rs.getString("from_tag"), rs.getString("from_clan"),
				rs.getString("to_tag"), rs.getString("to_clan"), rs.getString("join_game"),
				rs.getString("recruit_title"), rs.getString("from_discord"), rs.getString("to_server"),
				rs.getString("to_invite"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

	private static String[] strings(Collection<UUID> ids) {
		var out = new ArrayList<String>(ids.size());
		ids.forEach(id -> out.add(id.toString()));
		return out.toArray(String[]::new);
	}

}
