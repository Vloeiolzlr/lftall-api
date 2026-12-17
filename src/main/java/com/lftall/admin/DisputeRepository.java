package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.war.DisputeStatus;
import com.lftall.war.WarState;

/**
 * 대전 분쟁 판정 (6-4, #43) — clan_war_disputes (V4) + 경기 · 두 팀 · 증빙.
 * outcome · score 는 DB 에선 경기 기준 (A = 경기의 a 팀, score 는 a 기준). 화면의 a · b(노쇼면 a = 신고한 팀)로 바꾸는 건 서비스.
 * 노쇼 자동 몰수(WarJob)와 겹치지 않게 경기 → 분쟁 순서로 잠금 (몰수 작업도 경기를 먼저 잠금)
 */
@Repository
public class DisputeRepository {

	/** 분쟁 한 건 + 경기 + 두 팀 (a · b 는 경기 기준) */
	record DisputeRow(UUID id, UUID warId, String kind, DisputeStatus status, Instant openedAt, Instant explainUntil,
			String outcome, String score, String reason, Instant decidedAt, String deciderLevel, String deciderName,
			String game, String format, Instant startsAt, boolean promo, WarState warState, Team a, Team b,
			String aReport, String bReport, Instant aReportedAt, Instant bReportedAt) {
	}

	record Team(UUID id, String tag, String clanName, String league, int rating) {
	}

	/** 증빙 한 건 — kind REPORT(결과) · NOSHOW(노쇼 신고) · EXPLAIN(소명) */
	record Evidence(UUID teamId, String kind, String text, List<String> shots, Instant at) {
	}

	private static final String SELECT = """
			SELECT d.id, d.war_id, d.kind, d.status, d.opened_at, d.explain_until, d.outcome, d.score, d.reason,
			       d.decided_at, ad.level AS decider_level, ad.name AS decider_name,
			       w.game, w.format, w.starts_at, w.promo, w.state AS war_state,
			       w.a_report, w.b_report, w.a_reported_at, w.b_reported_at,
			       ta.id AS a_id, ca.tag::text AS a_tag, ca.name AS a_name, ta.league AS a_league, ta.rating AS a_rating,
			       tb.id AS b_id, cb.tag::text AS b_tag, cb.name AS b_name, tb.league AS b_league, tb.rating AS b_rating
			FROM clan_war_disputes d
			JOIN clan_wars w ON w.id = d.war_id
			JOIN clan_teams ta ON ta.id = w.team_a_id JOIN clans ca ON ca.id = ta.clan_id
			JOIN clan_teams tb ON tb.id = w.team_b_id JOIN clans cb ON cb.id = tb.clan_id
			LEFT JOIN admin_accounts ad ON ad.id = d.decided_by
			""";

	private final JdbcTemplate jdbc;

	public DisputeRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 목록 — 대기는 오래된 순 전부, 완료는 최근 순 limit 건. status null = 둘 다 (대기 먼저) */
	public List<DisputeRow> list(DisputeStatus status, int decidedLimit) {
		List<DisputeRow> open = status == DisputeStatus.DECIDED ? List.of()
				: jdbc.query(SELECT + "WHERE d.status = 'OPEN' ORDER BY d.opened_at", this::row);
		List<DisputeRow> decided = status == DisputeStatus.OPEN ? List.of()
				: jdbc.query(SELECT + "WHERE d.status = 'DECIDED' ORDER BY d.decided_at DESC LIMIT ?", this::row,
						decidedLimit);
		return Stream.concat(open.stream(), decided.stream()).toList();
	}

	public Optional<DisputeRow> find(UUID id) {
		return jdbc.query(SELECT + "WHERE d.id = ?", this::row, id).stream().findFirst();
	}

	/** 경기를 먼저 잠그고 (몰수 작업과 같은 순서) 분쟁을 잠근 뒤 다시 읽기 */
	public Optional<DisputeRow> lock(UUID id) {
		UUID warId = jdbc.query("SELECT war_id FROM clan_war_disputes WHERE id = ?",
				(rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElse(null);
		if (warId == null) {
			return Optional.empty();
		}
		jdbc.query("SELECT id FROM clan_wars WHERE id = ? FOR UPDATE", (rs, i) -> null, warId);
		jdbc.query("SELECT id FROM clan_war_disputes WHERE id = ? FOR UPDATE", (rs, i) -> null, id);
		return find(id);
	}

	/** 경기의 모든 증빙 (오래된 순) */
	public List<Evidence> evidence(UUID warId) {
		return jdbc.query("""
				SELECT team_id, kind, text, screenshots, created_at FROM clan_war_evidence
				WHERE war_id = ? ORDER BY created_at""",
				(rs, i) -> new Evidence(rs.getObject("team_id", UUID.class), rs.getString("kind"), rs.getString("text"),
						Arrays.asList((String[]) rs.getArray("screenshots").getArray()), instant(rs, "created_at")),
				warId);
	}

	/** 두 팀이 이 경기 전에 확정된 대전 수 */
	public int pastWars(UUID warId, UUID teamA, UUID teamB) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM clan_wars
				WHERE id <> ? AND state = 'DONE'
				  AND ((team_a_id = ? AND team_b_id = ?) OR (team_a_id = ? AND team_b_id = ?))""", Integer.class,
				warId, teamA, teamB, teamB, teamA);
	}

	/** 두 팀 중 한 팀이라도 낀 다른 분쟁 수 */
	public int pastDisputes(UUID warId, UUID teamA, UUID teamB) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM clan_war_disputes d JOIN clan_wars w ON w.id = d.war_id
				WHERE d.war_id <> ? AND (w.team_a_id IN (?, ?) OR w.team_b_id IN (?, ?))""", Integer.class,
				warId, teamA, teamB, teamA, teamB);
	}

	/** 최근 30일 이 팀이 노쇼로 신고당한 수 (이 경기 빼고) */
	public int noShowsAgainst(UUID warId, UUID teamId) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM clan_war_evidence e JOIN clan_wars w ON w.id = e.war_id
				WHERE e.kind = 'NOSHOW' AND e.war_id <> ? AND e.team_id <> ? AND ? IN (w.team_a_id, w.team_b_id)
				  AND e.created_at > now() - interval '30 days'""", Integer.class, warId, teamId, teamId);
	}

	/** 판정 기록 — outcome 은 경기 기준 A · B · VOID, scoreA 는 a 기준 (무효면 null) */
	public void decide(UUID id, String outcome, String scoreA, String reason, UUID adminId) {
		jdbc.update("""
				UPDATE clan_war_disputes SET status = 'DECIDED', outcome = ?, score = ?, reason = ?,
				       decided_by = ?, decided_at = now()
				WHERE id = ?""", outcome, scoreA, reason, adminId, id);
	}

	/** 무효 → 경기 취소 (기록 · 레이팅 없음, 화면에서 빠짐) */
	public void voidWar(UUID warId) {
		jdbc.update("UPDATE clan_wars SET state = 'CANCELED', auto_confirm_at = NULL WHERE id = ?", warId);
	}

	// ─────────── 안쪽 ───────────

	private DisputeRow row(ResultSet rs, int i) throws SQLException {
		return new DisputeRow(rs.getObject("id", UUID.class), rs.getObject("war_id", UUID.class), rs.getString("kind"),
				DisputeStatus.valueOf(rs.getString("status")), instant(rs, "opened_at"), instant(rs, "explain_until"), rs.getString("outcome"),
				rs.getString("score"), rs.getString("reason"), instant(rs, "decided_at"), rs.getString("decider_level"),
				rs.getString("decider_name"), rs.getString("game"), rs.getString("format"), instant(rs, "starts_at"),
				rs.getBoolean("promo"), WarState.valueOf(rs.getString("war_state")), team(rs, "a"), team(rs, "b"),
				rs.getString("a_report"), rs.getString("b_report"), instant(rs, "a_reported_at"),
				instant(rs, "b_reported_at"));
	}

	private static Team team(ResultSet rs, String p) throws SQLException {
		return new Team(rs.getObject(p + "_id", UUID.class), rs.getString(p + "_tag"), rs.getString(p + "_name"),
				rs.getString(p + "_league"), rs.getInt(p + "_rating"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

}
