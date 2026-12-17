package com.lftall.inbox;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 신청함 = requests 표 (kind MATCH · MERC · OFFER · JOIN, WAR 는 만들지 않음).
 * 받은 신청: 나에게 온 것 (to_user_id), 내가 클랜장 · 운영진인 클랜에 온 것 (to_clan_id),
 *           상대 구함 · 용병 구함이면 그 글 팀의 팀장에게도.
 * 보낸 신청: 내가 보낸 것 (from_user_id), 내가 다루는 팀(팀장 · 그 클랜 클랜장 · 운영진)으로 보낸 것 (from_team_id).
 * 기한(expires_at)이 지난 대기 신청은 예약 작업이 CLOSED 로 바꾸기 전에도 마감으로 봄
 */
@Repository
public class InboxRepository {

	/** 목록 한 줄 — 상대 · 글 · 클랜 정보를 함께. received = 받은 신청이면 true */
	record ItemRow(UUID id, String kind, RequestStatus status, boolean expired, boolean received, boolean unread,
			Instant createdAt, String message, String position, String tier, String league, Boolean promo,
			Integer rosterSize, List<String> interestGames, UUID recruitId, String recruitTitle,
			UUID fromProfileId, String fromNickname, String fromDiscord, String deciderDiscord,
			UUID fromClanId, String fromClanName, String fromClanTag,
			String postTitle, String postGame, String postServer, Instant postStartsAt, String postFormat,
			String postMinTier, UUID postClanId, String postClanName, String postClanTag,
			UUID authorProfileId, String authorNickname,
			UUID toClanId, String toClanName, String toClanTag, String joinGame, String joinServer) {
	}

	/** 처리할 신청 하나 (잠금). canReceive · canSend = 보는 사람이 받은 쪽 · 보낸 쪽으로 다룰 수 있는지 */
	record ActionRow(UUID id, String kind, boolean pending, UUID toClanId, UUID fromTeamId, UUID boardPostId,
			String message, boolean canReceive, boolean canSend) {
	}

	/** 보는 사람(?)이 받은 쪽인지 — 파라미터 ? 3개 (me, me, me) */
	private static final String RECEIVED = """
			(r.to_user_id = ?
			 OR r.to_clan_id IN (SELECT clan_id FROM clan_members WHERE user_id = ? AND role IN ('LEADER', 'STAFF'))
			 OR (r.kind IN ('MATCH', 'MERC') AND bt.lead_user_id = ?))""";

	/** 보는 사람(?)이 보낸 쪽인지 — 파라미터 ? 3개 (me, me, me) */
	private static final String SENT = """
			(r.from_user_id = ?
			 OR ft.lead_user_id = ?
			 OR ft.clan_id IN (SELECT clan_id FROM clan_members WHERE user_id = ? AND role IN ('LEADER', 'STAFF')))""";

	/** 신청 + 글 팀(bt) + 보낸 팀(ft) */
	private static final String FROM = """
			FROM requests r
			LEFT JOIN board_posts b ON b.id = r.board_post_id
			LEFT JOIN clan_teams bt ON bt.id = b.clan_team_id
			LEFT JOIN clan_teams ft ON ft.id = r.from_team_id
			""";

	private final JdbcTemplate jdbc;

	public InboxRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 받은 · 보낸 신청 — 최신순 200개 */
	public List<ItemRow> list(UUID me) {
		return jdbc.query("""
				SELECT r.id, r.kind, r.status, r.message, r.position, r.recruit_id, r.created_at,
				       (r.status = 'PENDING' AND r.expires_at <= now()) AS expired,
				       %1$s AS received,
				       CASE WHEN %1$s THEN r.to_unread ELSE r.from_unread END AS unread,
				       r.payload ->> 'tier' AS tier, r.payload ->> 'league' AS league,
				       (r.payload ->> 'promo')::boolean AS promo,
				       CASE WHEN jsonb_typeof(r.payload -> 'roster') = 'array'
				            THEN jsonb_array_length(r.payload -> 'roster') END AS roster_size,
				       ARRAY(SELECT jsonb_array_elements_text(coalesce(r.payload -> 'interestGames', '[]'))) AS interest,
				       rc.title AS recruit_title,
				       fp.id AS from_profile_id, fp.nickname::text AS from_nickname,
				       (SELECT handle FROM user_identities WHERE user_id = r.from_user_id AND provider = 'DISCORD') AS from_discord,
				       (SELECT handle FROM user_identities WHERE user_id = r.decided_by_user_id AND provider = 'DISCORD') AS decider_discord,
				       fc.id AS from_clan_id, fc.name AS from_clan_name, fc.tag::text AS from_clan_tag,
				       b.title AS post_title, b.game AS post_game, b.server AS post_server, b.starts_at AS post_starts_at,
				       b.format AS post_format, b.min_tier AS post_min_tier,
				       bc.id AS post_clan_id, bc.name AS post_clan_name, bc.tag::text AS post_clan_tag,
				       ap.id AS author_profile_id, ap.nickname::text AS author_nickname,
				       tc.id AS to_clan_id, tc.name AS to_clan_name, tc.tag::text AS to_clan_tag,
				       jt.game AS join_game, jt.server AS join_server
				%2$s
				LEFT JOIN clans bc ON bc.id = bt.clan_id
				LEFT JOIN clans fc ON fc.id = ft.clan_id
				LEFT JOIN clans tc ON tc.id = r.to_clan_id
				LEFT JOIN clan_teams jt ON jt.id = r.clan_team_id
				LEFT JOIN clan_recruits rc ON rc.id = r.recruit_id
				LEFT JOIN player_profiles fp ON fp.user_id = r.from_user_id
				LEFT JOIN player_profiles ap ON ap.user_id = b.author_user_id
				WHERE r.kind <> 'WAR' AND (%1$s OR %3$s)
				ORDER BY r.created_at DESC, r.id DESC LIMIT 200""".formatted(RECEIVED, FROM, SENT), this::item,
				me, me, me, me, me, me, me, me, me, me, me, me);
	}

	/** 열어 본 신청을 읽음으로 (받은 쪽 · 보낸 쪽 따로) */
	public void markRead(List<UUID> received, List<UUID> sent) {
		if (!received.isEmpty()) {
			jdbc.update("UPDATE requests SET to_unread = false WHERE id = ANY (?::uuid[]) AND to_unread",
					(Object) strings(received));
		}
		if (!sent.isEmpty()) {
			jdbc.update("UPDATE requests SET from_unread = false WHERE id = ANY (?::uuid[]) AND from_unread",
					(Object) strings(sent));
		}
	}

	/** 답하지 않은 받은 신청 수 (기한 안) */
	public int pendingCount(UUID me) {
		return jdbc.queryForObject("SELECT count(*) " + FROM + """
				WHERE r.kind <> 'WAR' AND r.status = 'PENDING' AND r.expires_at > now() AND """ + RECEIVED,
				Integer.class, me, me, me);
	}

	/** 처리할 신청을 잠그고 읽음 */
	public Optional<ActionRow> lock(UUID id, UUID me) {
		return jdbc.query("""
				SELECT r.id, r.kind, r.to_clan_id, r.from_team_id, r.board_post_id, r.message,
				       (r.status = 'PENDING' AND r.expires_at > now()) AS pending,
				       %1$s AS can_receive, %3$s AS can_send
				%2$s
				WHERE r.id = ? AND r.kind <> 'WAR'
				FOR UPDATE OF r""".formatted(RECEIVED, FROM, SENT),
				(rs, i) -> new ActionRow(rs.getObject("id", UUID.class), rs.getString("kind"),
						rs.getBoolean("pending"), rs.getObject("to_clan_id", UUID.class),
						rs.getObject("from_team_id", UUID.class), rs.getObject("board_post_id", UUID.class),
						rs.getString("message"), rs.getBoolean("can_receive"), rs.getBoolean("can_send")),
				me, me, me, me, me, me, id).stream().findFirst();
	}

	/** 게시판 신청 수락 · 거절 (가입 신청은 ClanJoinService 가 상태를 바꿈) */
	public void decide(UUID id, RequestStatus status) {
		jdbc.update("""
				UPDATE requests SET status = ?, decided_at = now(), from_unread = true, to_unread = false
				WHERE id = ? AND status = 'PENDING'""", status.name(), id);
	}

	/** 누가 수락 · 거절했는지 */
	public void setDecider(UUID id, UUID userId) {
		jdbc.update("UPDATE requests SET decided_by_user_id = ? WHERE id = ?", userId, id);
	}

	/** 보낸 대기 신청 취소 */
	public void cancel(UUID id) {
		jdbc.update("""
				UPDATE requests SET status = 'CANCELED', decided_at = now(), to_unread = false
				WHERE id = ? AND status = 'PENDING'""", id);
	}

	// ─────────── 안쪽 ───────────

	private ItemRow item(ResultSet rs, int i) throws SQLException {
		Integer roster = rs.getObject("roster_size", Integer.class);
		Boolean promo = rs.getObject("promo", Boolean.class);
		return new ItemRow(rs.getObject("id", UUID.class), rs.getString("kind"), RequestStatus.valueOf(rs.getString("status")),
				rs.getBoolean("expired"), rs.getBoolean("received"), rs.getBoolean("unread"),
				instant(rs, "created_at"), rs.getString("message"), rs.getString("position"), rs.getString("tier"),
				rs.getString("league"), promo, roster,
				Arrays.asList((String[]) rs.getArray("interest").getArray()), rs.getObject("recruit_id", UUID.class),
				rs.getString("recruit_title"), rs.getObject("from_profile_id", UUID.class),
				rs.getString("from_nickname"), rs.getString("from_discord"), rs.getString("decider_discord"),
				rs.getObject("from_clan_id", UUID.class), rs.getString("from_clan_name"),
				rs.getString("from_clan_tag"), rs.getString("post_title"), rs.getString("post_game"),
				rs.getString("post_server"), instant(rs, "post_starts_at"), rs.getString("post_format"),
				rs.getString("post_min_tier"), rs.getObject("post_clan_id", UUID.class),
				rs.getString("post_clan_name"), rs.getString("post_clan_tag"),
				rs.getObject("author_profile_id", UUID.class), rs.getString("author_nickname"),
				rs.getObject("to_clan_id", UUID.class), rs.getString("to_clan_name"), rs.getString("to_clan_tag"),
				rs.getString("join_game"), rs.getString("join_server"));
	}

	private static String[] strings(List<UUID> ids) {
		return ids.stream().map(UUID::toString).toArray(String[]::new);
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

}
