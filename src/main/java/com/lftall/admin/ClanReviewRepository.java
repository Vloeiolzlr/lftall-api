package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.clan.ClanReviewKind;
import com.lftall.common.ReviewStatus;

/** 클랜 심사 (V4 clan_reviews · clans · clan_teams). SQL 은 JdbcTemplate 로 직접 */
@Repository
public class ClanReviewRepository {

	/** 목록 한 줄 재료. teamsJson · checkJson = 신청할 때 저장한 사본 */
	public record Row(UUID reviewId, UUID clanId, String tag, String name, String intro, ClanReviewKind kind, String teamsJson,
			String checkJson, String applicantNickname, String applicantEmail, Instant submittedAt, String status,
			Instant decidedAt, String decision, String deciderLevel, String deciderName) {
	}

	/** 처리할 때 재료 — 대기 중 심사 1건 + 클랜 */
	public record Target(UUID reviewId, ClanReviewKind kind, UUID clanId, String tag, String name, UUID leaderUserId) {
	}

	/** 비슷한 이름 기준 (pg_trgm similarity) */
	static final double SIMILAR = 0.4;

	private final JdbcTemplate jdbc;

	public ClanReviewRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** status 가 null 이면 전체. 최신 신청순. 대기 중에 해체된 클랜은 뺌 */
	public List<Row> list(String status) {
		return jdbc.query("""
				SELECT r.id, r.clan_id, c.tag::text, c.name, c.intro, r.kind, r.teams::text, r.discord_check::text,
				       p.nickname::text, u.email, r.submitted_at, r.status, r.decided_at, r.decision, a.level, a.name
				  FROM clan_reviews r
				  JOIN clans c ON c.id = r.clan_id
				  JOIN users u ON u.id = r.applicant_user_id
				  LEFT JOIN player_profiles p ON p.user_id = r.applicant_user_id
				  LEFT JOIN admin_accounts a ON a.id = r.decided_by
				 WHERE (?::text IS NULL OR r.status = ?)
				   AND NOT (r.status = 'PENDING' AND c.status = 'DISBANDED')
				 ORDER BY r.submitted_at DESC
				""", this::row, status, status);
	}

	/**
	 * 이름이 비슷한 인증 구단 · 인증 클랜 (자기 클랜 빼고) 최대 5개, 비슷한 순.
	 * "NOVA Gaming (프로 구단 · 인증)" · "[SLD] Seoul Lions (클랜 · 인증)"
	 */
	public List<String> similar(UUID clanId, String name) {
		return jdbc.queryForList("""
				SELECT label FROM (
				    SELECT o.name || CASE WHEN o.level = 'PRO' THEN ' (프로 구단 · 인증)' ELSE ' (아마추어 구단 · 인증)' END AS label,
				           similarity(o.name, ?::text) AS s
				      FROM orgs o
				     WHERE o.verified AND o.hidden_at IS NULL
				    UNION ALL
				    SELECT '[' || c.tag || '] ' || c.name || ' (클랜 · 인증)', similarity(c.name, ?::text)
				      FROM clans c
				     WHERE c.status = 'APPROVED' AND c.id <> ?
				) x
				 WHERE s >= ?
				 ORDER BY s DESC, label
				 LIMIT 5""", String.class, name, name, clanId, SIMILAR);
	}

	/** 클랜이 있는지 (해체된 건 없는 셈) */
	public boolean clanExists(UUID clanId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM clans WHERE id = ? AND status <> 'DISBANDED')", Boolean.class, clanId));
	}

	/** 대기 중 심사 (FOR UPDATE — 두 관리자가 동시에 눌러도 한 번만) */
	public Optional<Target> lockPending(UUID clanId) {
		return jdbc.query("""
				SELECT r.id, r.kind, c.id, c.tag::text, c.name, c.leader_user_id
				  FROM clan_reviews r JOIN clans c ON c.id = r.clan_id
				 WHERE r.clan_id = ? AND r.status = 'PENDING' AND c.status <> 'DISBANDED'
				   FOR UPDATE OF r, c""",
				(rs, i) -> new Target(rs.getObject(1, UUID.class), ClanReviewKind.valueOf(rs.getString(2)), rs.getObject(3, UUID.class),
						rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class)),
				clanId).stream().findFirst();
	}

	public void decide(UUID reviewId, ReviewStatus status, UUID adminId, String decision, List<String> reasons,
			Boolean allowResubmit) {
		jdbc.update("""
				UPDATE clan_reviews SET status = ?, decided_by = ?, decided_at = now(), decision = ?,
				       reject_reasons = ?::text[], allow_resubmit = ?
				 WHERE id = ?""", status.name(), adminId, decision,
				reasons == null ? null : "{" + String.join(",", reasons.stream().map(ClanReviewRepository::pgQuote).toList()) + "}",
				allowResubmit, reviewId);
	}

	// ─────────── 승인 ───────────

	/** 새 클랜 → 인증 클랜 (태그 · 디스코드 중복은 이미 uq_clans_* 가 막고 있음) */
	public void approveClan(UUID clanId) {
		jdbc.update("""
				UPDATE clans SET status = 'APPROVED', verified_at = coalesce(verified_at, now()),
				       last_active_at = now()
				 WHERE id = ?""", clanId);
	}

	/** 대기 팀 → 운영. 레이팅 1,000 · 리그 비움 (배치 중 = 프로필 "2부") */
	public void activateTeams(UUID clanId) {
		jdbc.update("""
				UPDATE clan_teams SET status = 'ACTIVE', rating = 1000, league = NULL, placement_played = 0
				 WHERE clan_id = ? AND status = 'PENDING'""", clanId);
	}

	// ─────────── 반려 ───────────

	/** 새 클랜 반려 — 클랜 · 팀 줄은 기록으로 남기고 클랜원 · 명단만 지움 (클랜장이 바로 다시 신청할 수 있게) */
	public void rejectClan(UUID clanId) {
		jdbc.update("DELETE FROM clan_team_members WHERE clan_id = ?", clanId);
		jdbc.update("DELETE FROM clan_members WHERE clan_id = ?", clanId);
		jdbc.update("UPDATE clans SET status = 'REJECTED' WHERE id = ?", clanId);
	}

	/** 팀 추가 반려 — 대기 팀과 그 명단만 지움, 클랜은 그대로 */
	public void dropPendingTeams(UUID clanId) {
		jdbc.update("""
				DELETE FROM clan_team_members
				 WHERE team_id IN (SELECT id FROM clan_teams WHERE clan_id = ? AND status = 'PENDING')""", clanId);
		jdbc.update("DELETE FROM clan_teams WHERE clan_id = ? AND status = 'PENDING'", clanId);
	}

	// ─────────── 안쪽 ───────────

	private Row row(ResultSet rs, int i) throws SQLException {
		return new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
				rs.getString(5), ClanReviewKind.valueOf(rs.getString(6)), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
				instant(rs.getTimestamp(11)), rs.getString(12), instant(rs.getTimestamp(13)), rs.getString(14),
				rs.getString(15), rs.getString(16));
	}

	private static Instant instant(Timestamp t) {
		return t == null ? null : t.toInstant();
	}

	/** text[] 리터럴 한 칸 — 따옴표 · 역슬래시 이스케이프 */
	private static String pgQuote(String s) {
		return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

}
