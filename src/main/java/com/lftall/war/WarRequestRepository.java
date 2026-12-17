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

/**
 * 클랜대전 일정 변경 · 취소 요청(clan_war_requests)과 노쇼 분쟁(clan_war_disputes kind = NOSHOW) — 4-6 (#27).
 * 요청은 한 경기에 대기 중(PENDING) 하나, expires_at 이 지나면 끝난 것으로 봄 (WarJob 이 EXPIRED 로 정리)
 */
@Repository
public class WarRequestRepository {

	/** 대기 중인 요청 — type RESCHEDULE · CANCEL, proposedAt = 바꾸려는 시각 (취소면 null) */
	record RequestRow(UUID id, String type, UUID byTeam, Instant proposedAt, String note, Instant expiresAt) {
	}

	/** 노쇼 분쟁 — reporterTeam = 신고한 팀, explained = 신고당한 팀이 소명했는지 */
	record NoShowRow(UUID warId, DisputeStatus status, UUID reporterTeam, Instant explainUntil, boolean explained) {
	}

	private final JdbcTemplate jdbc;

	public WarRequestRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	// ─────────── 일정 변경 · 취소 요청 ───────────

	/** 아직 답할 수 있는 요청 (기한이 지났지만 정리 전인 것은 뺌) */
	public Optional<RequestRow> pending(UUID warId) {
		return jdbc.query("""
				SELECT id, type, by_team_id, proposed_at, note, expires_at FROM clan_war_requests
				WHERE war_id = ? AND status = 'PENDING' AND expires_at > now()""", this::request, warId)
			.stream()
			.findFirst();
	}

	/** 새 요청 — 기한이 지난 대기 요청이 남아 있으면 먼저 EXPIRED 로 (대기 중 하나 제약 때문) */
	public void insert(UUID warId, String type, UUID byTeam, Instant proposedAt, String note, Instant expiresAt) {
		jdbc.update("""
				UPDATE clan_war_requests SET status = 'EXPIRED'
				WHERE war_id = ? AND status = 'PENDING' AND expires_at <= now()""", warId);
		jdbc.update("""
				INSERT INTO clan_war_requests (war_id, type, by_team_id, proposed_at, note, expires_at)
				VALUES (?, ?, ?, ?, ?, ?)""", warId, type, byTeam, ts(proposedAt), note, ts(expiresAt));
	}

	/** 답 · 철회 — status 는 ACCEPTED · DECLINED · WITHDRAWN */
	public void close(UUID requestId, WarRequestStatus status) {
		jdbc.update("UPDATE clan_war_requests SET status = ?, answered_at = now() WHERE id = ?", status.name(), requestId);
	}

	/** 기한이 지난 대기 요청 → EXPIRED (원래 일정 그대로) */
	public int expire() {
		return jdbc.update("""
				UPDATE clan_war_requests SET status = 'EXPIRED' WHERE status = 'PENDING' AND expires_at <= now()""");
	}

	// ─────────── 노쇼 ───────────

	/** 노쇼 신고 → DISPUTE + 분쟁(NOSHOW), 24시간 안에 소명이 없으면 몰수승 */
	public void openNoShow(UUID warId) {
		jdbc.update("UPDATE clan_wars SET state = 'DISPUTE', auto_confirm_at = NULL WHERE id = ?", warId);
		jdbc.update("""
				INSERT INTO clan_war_disputes (war_id, kind, explain_until)
				VALUES (?, 'NOSHOW', now() + interval '24 hours')""", warId);
	}

	public Optional<NoShowRow> noShow(UUID warId) {
		return jdbc.query("""
				SELECT d.war_id, d.status, d.explain_until,
				       (SELECT e.team_id FROM clan_war_evidence e
				        WHERE e.war_id = d.war_id AND e.kind = 'NOSHOW' ORDER BY e.created_at LIMIT 1) AS reporter,
				       EXISTS (SELECT 1 FROM clan_war_evidence e WHERE e.war_id = d.war_id AND e.kind = 'EXPLAIN') AS explained
				FROM clan_war_disputes d WHERE d.war_id = ? AND d.kind = 'NOSHOW'""",
				(rs, i) -> new NoShowRow(rs.getObject("war_id", UUID.class), DisputeStatus.valueOf(rs.getString("status")),
						rs.getObject("reporter", UUID.class), instant(rs, "explain_until"),
						rs.getBoolean("explained")),
				warId).stream().findFirst();
	}

	/** 소명 기한이 지났는데 소명이 없는 노쇼 분쟁 */
	public List<UUID> dueForfeits() {
		return jdbc.queryForList("""
				SELECT d.war_id FROM clan_war_disputes d
				WHERE d.status = 'OPEN' AND d.kind = 'NOSHOW' AND d.explain_until <= now()
				  AND NOT EXISTS (SELECT 1 FROM clan_war_evidence e WHERE e.war_id = d.war_id AND e.kind = 'EXPLAIN')
				ORDER BY d.explain_until LIMIT 100""", UUID.class);
	}

	/** 자동 몰수승 판정 기록 — outcome A · B, score 는 a 기준, decided_by 는 비움 (운영팀 판정 아님) */
	public void decideForfeit(UUID warId, String outcome, String scoreA) {
		jdbc.update("""
				UPDATE clan_war_disputes SET status = 'DECIDED', outcome = ?, score = ?,
				       reason = '노쇼 신고 후 24시간 안에 소명이 없어 몰수승', decided_at = now()
				WHERE war_id = ?""", outcome, scoreA, warId);
	}

	// ─────────── 안쪽 ───────────

	private RequestRow request(ResultSet rs, int i) throws SQLException {
		return new RequestRow(rs.getObject("id", UUID.class), rs.getString("type"),
				rs.getObject("by_team_id", UUID.class), instant(rs, "proposed_at"), rs.getString("note"),
				instant(rs, "expires_at"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

	private static OffsetDateTime ts(Instant at) {
		return at == null ? null : at.atOffset(ZoneOffset.UTC);
	}

}
