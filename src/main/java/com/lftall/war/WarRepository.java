package com.lftall.war;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.clan.TeamStatus;

/**
 * 클랜대전 = clan_wars · clan_war_lineups · clan_war_evidence · clan_war_disputes · clan_team_league_changes 표.
 * a = 신청한 팀, b = 받은 팀, 스코어는 각 팀 기준 문자열 ("3 : 2").
 * 받은 신청(PROPOSED)은 proposal_until(만들거나 역제안한 뒤 48시간, 경기 시각이 더 빠르면 그때)이 지나면
 * 끝난 것으로 봄 (WarJob 이 CANCELED 로 정리)
 */
@Repository
public class WarRepository {

	/** 대전 한 개 */
	record WarRow(UUID id, String game, String server, UUID teamA, UUID teamB, String kind, boolean promo,
			String format, Instant startsAt, String message, WarState state, String aReport, String bReport,
			Instant autoConfirmAt, Instant createdAt, Instant proposalUntil) {

		/** 받은 신청이 아직 답할 수 있는지 */
		boolean proposalOpen(Instant now) {
			return state == WarState.PROPOSED && proposalUntil != null && now.isBefore(proposalUntil)
					&& now.isBefore(startsAt);
		}
	}

	/** 게임 팀 한 개 + 클랜 태그 · 이름 */
	record TeamRow(UUID id, UUID clanId, String tag, String clanName, String game, String server, UUID leadUserId,
			TeamStatus status, int rating, String league, int placementPlayed, int wins, int losses) {
	}

	/** 팀 명단 한 줄 */
	record RosterRow(UUID userId, String nickname, String position, String tier) {
	}

	/** 출전 명단 한 줄 */
	record LineupRow(UUID userId, String nickname, String position, String tier, boolean sub) {
	}

	/** 진행 중 대전 + 상대 팀 */
	record ActiveRow(WarRow war, String oppTag, String oppName, int oppRating) {
	}

	/** 확정된 대전 + 상대 팀 */
	record HistoryRow(UUID id, boolean mineIsA, String oppTag, String oppName, String kind, Instant startsAt,
			String finalScore, UUID winner, Integer aDelta, Integer bDelta, boolean judged) {
	}

	private static final String PROPOSAL_LIVE = """
			(w.state <> 'PROPOSED' OR (w.proposal_until > now() AND w.starts_at > now()))""";

	private static final String TEAM_SELECT = """
			SELECT t.id, t.clan_id, c.tag::text AS tag, c.name AS clan_name, t.game, t.server, t.lead_user_id,
			       t.status, t.rating, t.league, t.placement_played, t.wins, t.losses
			FROM clan_teams t JOIN clans c ON c.id = t.clan_id
			""";

	private final JdbcTemplate jdbc;

	public WarRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 대전 ───────────

	public Optional<WarRow> find(UUID id) {
		return jdbc.query("SELECT * FROM clan_wars w WHERE w.id = ?", this::war, id).stream().findFirst();
	}

	/** 같은 대전을 두 팀이 동시에 고치지 않게 잠그고 읽기 */
	public Optional<WarRow> lock(UUID id) {
		return jdbc.query("SELECT * FROM clan_wars w WHERE w.id = ? FOR UPDATE", this::war, id).stream()
			.findFirst();
	}

	/** 서비스 안쪽에서만 (대전 게시판 수락 등) — state 는 PROPOSED(답 기한 48시간) 또는 SCHEDULED */
	public UUID insert(String game, String server, UUID teamA, UUID teamB, boolean promo, String format,
			Instant startsAt, String message, WarState state, UUID boardPostId) {
		return jdbc.queryForObject("""
				INSERT INTO clan_wars (game, server, team_a_id, team_b_id, promo, format, starts_at, message, state,
				                       board_post_id, proposal_until)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
				        CASE WHEN ? = 'PROPOSED' THEN least(now() + interval '48 hours', ?) END)
				RETURNING id""", UUID.class, game, server, teamA, teamB, promo, format, ts(startsAt), message, state.name(),
				boardPostId, state.name(), ts(startsAt));
	}

	/**
	 * 받은 신청에 역제안 — 역제안한 팀이 보낸 쪽(a)이 되고 경기 시각 · 메시지가 바뀜,
	 * 답 기한은 다시 48시간 (새 경기 시각이 더 빠르면 그때까지)
	 */
	public void counter(UUID id, UUID newA, UUID newB, Instant startsAt, String message) {
		jdbc.update("""
				UPDATE clan_wars SET team_a_id = ?, team_b_id = ?, starts_at = ?, message = ?,
				       proposal_until = least(now() + interval '48 hours', ?)
				WHERE id = ?""", newA, newB, ts(startsAt), message, ts(startsAt), id);
	}

	/** 일정 변경 요청에 동의 → 경기 시각 바꿈 (명단은 그대로) */
	public void reschedule(UUID id, Instant startsAt) {
		jdbc.update("UPDATE clan_wars SET starts_at = ? WHERE id = ?", ts(startsAt), id);
	}

	public void setState(UUID id, WarState state) {
		jdbc.update("UPDATE clan_wars SET state = ? WHERE id = ?", state.name(), id);
	}

	/** 결과 입력 (a 쪽이면 a_report). 처음 입력이면 48시간 뒤 자동 확정 시각을 정함 */
	public void report(UUID id, boolean sideA, String score) {
		String col = sideA ? "a" : "b";
		jdbc.update("""
				UPDATE clan_wars SET state = 'REPORTING', %1$s_report = ?, %1$s_reported_at = now(),
				       auto_confirm_at = coalesce(auto_confirm_at, now() + interval '48 hours')
				WHERE id = ?""".formatted(col), score, id);
	}

	/** 양쪽 결과가 다름 → 분쟁 (관리자 판정은 6단계) */
	public void dispute(UUID id) {
		jdbc.update("UPDATE clan_wars SET state = 'DISPUTE', auto_confirm_at = NULL WHERE id = ?", id);
		jdbc.update("INSERT INTO clan_war_disputes (war_id, kind) VALUES (?, 'MISMATCH') ON CONFLICT (war_id) DO NOTHING",
				id);
	}

	/** 확정 — finalScore 는 a 기준 */
	public void confirm(UUID id, String finalScore, UUID winner, int aDelta, int bDelta) {
		jdbc.update("""
				UPDATE clan_wars SET state = 'DONE', final_score = ?, winner_team_id = ?, a_delta = ?, b_delta = ?,
				       auto_confirm_at = NULL, confirmed_at = now()
				WHERE id = ?""", finalScore, winner, aDelta, bDelta, id);
	}

	/** 답할 시간이 지난 받은 신청 → CANCELED */
	public int expireProposals() {
		return jdbc.update("""
				UPDATE clan_wars SET state = 'CANCELED'
				WHERE state = 'PROPOSED' AND (proposal_until <= now() OR starts_at <= now())""");
	}

	/** 한쪽만 입력하고 48시간이 지난 대전 */
	public List<UUID> dueConfirms() {
		return jdbc.queryForList("""
				SELECT id FROM clan_wars WHERE state = 'REPORTING' AND auto_confirm_at <= now()
				ORDER BY auto_confirm_at LIMIT 100""", UUID.class);
	}

	/** 증빙 — kind 는 REPORT(결과) · NOSHOW(노쇼 신고) · EXPLAIN(소명) */
	public void insertEvidence(UUID warId, UUID teamId, String kind, String text, List<String> screenshots) {
		jdbc.update("""
				INSERT INTO clan_war_evidence (war_id, team_id, kind, text, screenshots) VALUES (?, ?, ?, ?, ?::text[])""",
				warId, teamId, kind, text, screenshots.toArray(String[]::new));
	}

	// ─────────── 팀 ───────────

	public Optional<TeamRow> team(UUID id) {
		return jdbc.query(TEAM_SELECT + "WHERE t.id = ?", this::teamRow, id).stream().findFirst();
	}

	/** 레이팅을 바꾸기 전에 두 팀을 id 순서로 잠금 (교착 방지) */
	public void lockTeams(UUID a, UUID b) {
		jdbc.queryForList("SELECT id FROM clan_teams WHERE id IN (?, ?) ORDER BY id FOR UPDATE", UUID.class, a, b);
	}

	/** 운영 중 팀 — 만든 순서 (첫 팀 = 대표 팀) */
	public List<TeamRow> activeTeams(UUID clanId) {
		return jdbc.query(TEAM_SELECT + "WHERE t.clan_id = ? AND t.status = 'ACTIVE' ORDER BY t.created_at, t.id",
				this::teamRow, clanId);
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

	/** 결과 반영: 레이팅 · 승패 · 마지막 경기, 배치 중이면 배치 경기 수 +1. 바뀐 배치 경기 수를 돌려줌 */
	public int applyResult(UUID teamId, int delta, boolean won) {
		return jdbc.queryForObject("""
				UPDATE clan_teams SET rating = rating + ?, wins = wins + ?, losses = losses + ?, last_match_at = now(),
				       placement_played = CASE WHEN league IS NULL THEN placement_played + 1 ELSE placement_played END
				WHERE id = ? RETURNING placement_played""", Integer.class, delta, won ? 1 : 0, won ? 0 : 1, teamId);
	}

	/** 리그 바꾸기 + 이력 (PLACEMENT · PROMOTION · RELEGATION) */
	public void changeLeague(UUID teamId, String from, String to, String cause, UUID warId) {
		jdbc.update("UPDATE clan_teams SET league = ? WHERE id = ?", to, teamId);
		jdbc.update("""
				INSERT INTO clan_team_league_changes (team_id, from_league, to_league, cause, war_id)
				VALUES (?, ?, ?, ?, ?)""", teamId, from, to, cause, warId);
	}

	// ─────────── 권한 · 내 클랜 ───────────

	/** 클랜대전 화면의 "우리 클랜": 내가 클랜장 · 운영진인 인증 클랜, 없으면 내가 팀장인 팀의 인증 클랜 */
	public Optional<UUID> myClan(UUID userId) {
		return jdbc.queryForList("""
				SELECT clan_id FROM (
				    SELECT m.clan_id, 0 AS ord, m.joined_at AS at FROM clan_members m JOIN clans c ON c.id = m.clan_id
				    WHERE m.user_id = ? AND m.role IN ('LEADER', 'STAFF') AND c.status = 'APPROVED'
				    UNION ALL
				    SELECT t.clan_id, 1, t.created_at FROM clan_teams t JOIN clans c ON c.id = t.clan_id
				    WHERE t.lead_user_id = ? AND t.status = 'ACTIVE' AND c.status = 'APPROVED'
				) x ORDER BY ord, at LIMIT 1""", UUID.class, userId, userId).stream().findFirst();
	}

	/** 이 팀의 대전을 다룰 수 있는지: 그 클랜 클랜장 · 운영진 또는 그 팀 팀장 */
	public boolean canManage(UUID teamId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_teams t
				               LEFT JOIN clan_members m ON m.clan_id = t.clan_id AND m.user_id = ?
				               WHERE t.id = ? AND (t.lead_user_id = ? OR m.role IN ('LEADER', 'STAFF')))""",
				Boolean.class, userId, teamId, userId));
	}

	/** 이 팀 클랜의 클랜원인지 (권한 없음 403 과 남 404 를 가름) */
	public boolean inClanOf(UUID teamId, UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM clan_teams t JOIN clan_members m ON m.clan_id = t.clan_id
				               WHERE t.id = ? AND m.user_id = ?)""", Boolean.class, teamId, userId));
	}

	/** 직접 올린 공개 업로드인지 (결과 스크린샷 = WAR_SHOT) */
	public boolean ownsUpload(UUID userId, String storageKey) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM uploads
				               WHERE owner_user_id = ? AND purpose = 'WAR_SHOT' AND storage_key = ? AND NOT is_private)""",
				Boolean.class, userId, storageKey));
	}

	// ─────────── 명단 ───────────

	/** 팀 명단 — 들어온 순서 */
	public List<RosterRow> roster(UUID teamId) {
		return jdbc.query("""
				SELECT tm.user_id, p.nickname::text AS nickname, tm.position, tm.tier
				FROM clan_team_members tm JOIN player_profiles p ON p.user_id = tm.user_id
				WHERE tm.team_id = ? ORDER BY tm.joined_at, p.nickname""",
				(rs, i) -> new RosterRow(rs.getObject("user_id", UUID.class), rs.getString("nickname"),
						rs.getString("position"), rs.getString("tier")),
				teamId);
	}

	public List<LineupRow> lineup(UUID warId, UUID teamId) {
		return jdbc.query("""
				SELECT l.user_id, p.nickname::text AS nickname, l.position, l.tier, l.is_sub
				FROM clan_war_lineups l JOIN player_profiles p ON p.user_id = l.user_id
				WHERE l.war_id = ? AND l.team_id = ?""",
				(rs, i) -> new LineupRow(rs.getObject("user_id", UUID.class), rs.getString("nickname"),
						rs.getString("position"), rs.getString("tier"), rs.getBoolean("is_sub")),
				warId, teamId);
	}

	/** 우리 명단을 통째로 바꿈 */
	public void saveLineup(UUID warId, UUID teamId, List<LineupRow> rows) {
		jdbc.update("DELETE FROM clan_war_lineups WHERE war_id = ? AND team_id = ?", warId, teamId);
		for (LineupRow r : rows) {
			jdbc.update("""
					INSERT INTO clan_war_lineups (war_id, team_id, user_id, position, tier, is_sub)
					VALUES (?, ?, ?, ?, ?, ?)""", warId, teamId, r.userId(), r.position(), r.tier(), r.sub());
		}
	}

	/** 확정된 대전에 나간 선수들의 팀 명단 경기 수 +1 (가입 신청 화면의 warMatches) */
	public void countMatches(UUID warId) {
		jdbc.update("""
				UPDATE clan_team_members tm SET matches = matches + 1
				FROM clan_war_lineups l
				WHERE l.war_id = ? AND tm.team_id = l.team_id AND tm.user_id = l.user_id""", warId);
	}

	/** 배치 경기(이 팀의 처음 확정된 5경기) 주전 티어 */
	public List<String> placementTiers(UUID teamId) {
		return jdbc.queryForList("""
				SELECT l.tier FROM clan_war_lineups l
				WHERE l.team_id = ? AND NOT l.is_sub AND l.war_id IN (
				    SELECT id FROM clan_wars WHERE state = 'DONE' AND (team_a_id = ? OR team_b_id = ?)
				    ORDER BY confirmed_at, id LIMIT 5)""", String.class, teamId, teamId, teamId);
	}

	public List<String> rosterTiers(UUID teamId) {
		return jdbc.queryForList("SELECT tier FROM clan_team_members WHERE team_id = ?", String.class, teamId);
	}

	// ─────────── 화면 ───────────

	/** 진행 중 대전 (끝난 받은 신청 · 취소 · 확정 빼고) — 경기 시각 순 */
	public List<ActiveRow> active(UUID teamId) {
		return jdbc.query("""
				SELECT w.*, c.tag::text AS opp_tag, c.name AS opp_name, o.rating AS opp_rating
				FROM clan_wars w
				JOIN clan_teams o ON o.id = CASE WHEN w.team_a_id = ? THEN w.team_b_id ELSE w.team_a_id END
				JOIN clans c ON c.id = o.clan_id
				WHERE (w.team_a_id = ? OR w.team_b_id = ?)
				  AND w.state IN ('PROPOSED', 'SCHEDULED', 'REPORTING', 'DISPUTE') AND %s
				ORDER BY w.starts_at, w.id""".formatted(PROPOSAL_LIVE),
				(rs, i) -> new ActiveRow(war(rs, i), rs.getString("opp_tag"), rs.getString("opp_name"),
						rs.getInt("opp_rating")),
				teamId, teamId, teamId);
	}

	/** 확정된 대전 — 최근 경기 순 50개. judged = 운영팀이 판정 (노쇼 자동 몰수승은 아님) */
	public List<HistoryRow> history(UUID teamId) {
		return jdbc.query("""
				SELECT w.id, w.team_a_id = ? AS mine_is_a, c.tag::text AS opp_tag, c.name AS opp_name, w.kind,
				       w.starts_at, w.final_score, w.winner_team_id, w.a_delta, w.b_delta,
				       EXISTS (SELECT 1 FROM clan_war_disputes d WHERE d.war_id = w.id AND d.decided_by IS NOT NULL) AS judged
				FROM clan_wars w
				JOIN clan_teams o ON o.id = CASE WHEN w.team_a_id = ? THEN w.team_b_id ELSE w.team_a_id END
				JOIN clans c ON c.id = o.clan_id
				WHERE (w.team_a_id = ? OR w.team_b_id = ?) AND w.state = 'DONE'
				ORDER BY w.starts_at DESC, w.id DESC LIMIT 50""",
				(rs, i) -> new HistoryRow(rs.getObject("id", UUID.class), rs.getBoolean("mine_is_a"),
						rs.getString("opp_tag"), rs.getString("opp_name"), rs.getString("kind"),
						instant(rs, "starts_at"), rs.getString("final_score"),
						rs.getObject("winner_team_id", UUID.class), rs.getObject("a_delta", Integer.class),
						rs.getObject("b_delta", Integer.class), rs.getBoolean("judged")),
				teamId, teamId, teamId, teamId);
	}

	// ─────────── 안쪽 ───────────

	private WarRow war(ResultSet rs, int i) throws SQLException {
		return new WarRow(rs.getObject("id", UUID.class), rs.getString("game"), rs.getString("server"),
				rs.getObject("team_a_id", UUID.class), rs.getObject("team_b_id", UUID.class), rs.getString("kind"),
				rs.getBoolean("promo"), rs.getString("format"), instant(rs, "starts_at"), rs.getString("message"),
				WarState.valueOf(rs.getString("state")), rs.getString("a_report"), rs.getString("b_report"),
				instant(rs, "auto_confirm_at"), instant(rs, "created_at"), instant(rs, "proposal_until"));
	}

	private TeamRow teamRow(ResultSet rs, int i) throws SQLException {
		return new TeamRow(rs.getObject("id", UUID.class), rs.getObject("clan_id", UUID.class), rs.getString("tag"),
				rs.getString("clan_name"), rs.getString("game"), rs.getString("server"),
				rs.getObject("lead_user_id", UUID.class), TeamStatus.valueOf(rs.getString("status")), rs.getInt("rating"),
				rs.getString("league"), rs.getInt("placement_played"), rs.getInt("wins"), rs.getInt("losses"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

	private static OffsetDateTime ts(Instant at) {
		return at == null ? null : at.atOffset(ZoneOffset.UTC);
	}

}
