package com.lftall.tournament;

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
 * 대회 제보 = tournament_tips 표 (#150). OPEN(새 제보) → USED(관리자가 이 제보로 글 씀) 또는 CLOSED(사유 필수).
 * 원문 링크 비교는 sameSource() 규칙: 앞뒤 공백 · 끝 / 를 빼고 대소문자 무시
 */
@Repository
public class TournamentTipRepository {

	/** 표 한 줄 */
	record Tip(UUID id, UUID userId, String sourceUrl, String game, String memo, TipStatus status, UUID tournamentId,
			String closeReason, Instant createdAt, Instant handledAt) {
	}

	/** 관리자 목록 한 줄 = 제보 + 제보자 이름 · 역할 + 같은 원문의 대회 글 id (있으면) */
	record AdminTipRow(Tip tip, String reporterName, String reporterRole, UUID duplicateOf) {
	}

	/** 원문 링크 같은지 비교할 SQL 식 (칸 이름 → 정리된 값) */
	static String norm(String column) {
		return "lower(rtrim(btrim(" + column + "), '/'))";
	}

	private final JdbcTemplate jdbc;

	public TournamentTipRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public UUID insert(UUID userId, String sourceUrl, String game, String memo) {
		return jdbc.queryForObject("""
				INSERT INTO tournament_tips (user_id, source_url, game, memo) VALUES (?, ?, ?, ?) RETURNING id""",
				UUID.class, userId, sourceUrl, game, memo);
	}

	/** 하루 제보 제한용 — since 이후 제보 수 */
	public long countSince(UUID userId, Instant since) {
		return jdbc.queryForObject("SELECT count(*) FROM tournament_tips WHERE user_id = ? AND created_at > ?",
				Long.class, userId, since.atOffset(ZoneOffset.UTC));
	}

	/** 내 제보 — 최근순 */
	public List<Tip> mine(UUID userId) {
		return jdbc.query("SELECT * FROM tournament_tips WHERE user_id = ? ORDER BY created_at DESC",
				TournamentTipRepository::tip, userId);
	}

	/** 처리 전 잠금 */
	public Optional<Tip> lock(UUID id) {
		return jdbc.query("SELECT * FROM tournament_tips WHERE id = ? FOR UPDATE", TournamentTipRepository::tip, id)
			.stream()
			.findFirst();
	}

	/**
	 * 관리자 목록 (최대 limit). status = OPEN(오래된 순) · USED · CLOSED · null(전체, 최근순).
	 * duplicateOf = 원문 링크가 같은 대회 글 중 공개(승인 · 안 숨김) 글, 없으면 아무 대회 글 (가장 최근)
	 */
	public List<AdminTipRow> adminList(TipStatus status, int limit) {
		String where = status == null ? "" : "WHERE p.status = '" + status.name() + "'";
		String order = status == TipStatus.OPEN ? "p.created_at ASC" : "p.created_at DESC";
		return jdbc.query("""
				SELECT p.*, u.display_name AS reporter_name, u.role AS reporter_role,
				       (SELECT t.id FROM tournaments t WHERE %s = %s
				         ORDER BY (t.status = 'APPROVED' AND t.hidden_at IS NULL) DESC, t.created_at DESC LIMIT 1) AS dup
				FROM tournament_tips p JOIN users u ON u.id = p.user_id
				%s ORDER BY %s LIMIT ?""".formatted(norm("t.source_url"), norm("p.source_url"), where, order),
				(rs, i) -> new AdminTipRow(tip(rs, i), rs.getString("reporter_name"), rs.getString("reporter_role"),
						rs.getObject("dup", UUID.class)),
				limit);
	}

	public void markUsed(UUID id, UUID tournamentId) {
		jdbc.update("UPDATE tournament_tips SET status = 'USED', tournament_id = ?, handled_at = now() WHERE id = ?",
				tournamentId, id);
	}

	public void close(UUID id, String reason) {
		jdbc.update("UPDATE tournament_tips SET status = 'CLOSED', close_reason = ?, handled_at = now() WHERE id = ?",
				reason, id);
	}

	/** 사이드바 배지 · 대시보드 할 일 — 열린 제보 수 */
	public long countOpen() {
		return jdbc.queryForObject("SELECT count(*) FROM tournament_tips WHERE status = 'OPEN'", Long.class);
	}

	private static Tip tip(ResultSet rs, int i) throws SQLException {
		return new Tip(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
				rs.getString("source_url"), rs.getString("game"), rs.getString("memo"), TipStatus.valueOf(rs.getString("status")),
				rs.getObject("tournament_id", UUID.class), rs.getString("close_reason"), instant(rs, "created_at"),
				instant(rs, "handled_at"));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

}
