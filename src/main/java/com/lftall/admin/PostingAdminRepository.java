package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.posting.PostingStatus;

/**
 * 공고 관리 (6-6, #47) — postings · 미처리 신고 묶음 · 처리 기록(audit_log). SQL 은 JdbcTemplate 로 직접.
 * 숨김(hidden_at)은 status 와 따로라서 숨김 해제 = hidden_at 만 비우면 숨기기 전 상태
 */
@Repository
public class PostingAdminRepository {

	/** 목록 한 줄 (이력 빼고). caseId = 미처리 신고 묶음 */
	public record Row(UUID id, String title, String org, boolean verified, String level, String game,
			String position, String region, String status, Instant hiddenAt, String hiddenReason, LocalDate deadline,
			Instant createdAt, boolean overdue, long views, long applies, UUID caseId, long openReports,
			String reportReason, String sectionsJson, String contactDiscord, String contactEmail, boolean managed) {
	}

	/** 이력 한 줄 (처리 기록). tone = audit_log.tone */
	public record History(UUID postingId, Instant at, String action, String tone, String note, String by) {
	}

	/** 처리할 공고 (FOR UPDATE) */
	public record Target(UUID id, String title, UUID ownerUserId, PostingStatus status, boolean hidden) {
	}

	private static final String FILTER_FROM = """
			  FROM postings p JOIN orgs o ON o.id = p.org_id
			""";

	private final JdbcTemplate jdbc;

	public PostingAdminRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 목록. q = 제목 · 구단 이름 일부, level = PRO · AMATEUR, status = OPEN · CLOSED · HIDDEN.
	 * 거른 것 중 최근 등록순 limit 개 + 미처리 신고가 있는 공고는 그 밖이어도 포함
	 */
	public List<Row> list(String q, String level, String status, int limit) {
		var where = new ArrayList<String>();
		var args = new ArrayList<Object>();
		if (q != null) {
			String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			where.add("(p.title ILIKE ? OR o.name ILIKE ?)");
			args.add(like);
			args.add(like);
		}
		if (level != null) {
			where.add("p.level = ?");
			args.add(level);
		}
		if ("HIDDEN".equals(status)) {
			where.add("p.hidden_at IS NOT NULL");
		}
		else if (status != null) {
			where.add("p.hidden_at IS NULL AND p.status = ?");
			args.add(status);
		}
		String filter = where.isEmpty() ? "true" : String.join(" AND ", where);
		var all = new ArrayList<Object>(args);
		all.add(limit);
		all.addAll(args);
		return jdbc.query("""
				WITH picked AS (
				    (SELECT p.id %1$s WHERE %2$s ORDER BY p.created_at DESC, p.id DESC LIMIT ?)
				    UNION
				    (SELECT p.id %1$s
				       JOIN report_cases c ON c.kind = 'POSTING' AND c.target_id = p.id AND c.status = 'OPEN'
				      WHERE %2$s)
				)
				SELECT p.id, p.title, o.name AS org, o.verified, p.level, p.game, p.position, p.region, p.status,
				       p.hidden_at, p.hidden_reason, p.deadline, p.created_at,
				       (p.status = 'OPEN' AND p.closes_at <= now()) AS overdue, p.views,
				       (SELECT count(*) FROM applications a
				         WHERE a.posting_id = p.id AND a.canceled_at IS NULL) AS applies,
				       c.id AS case_id,
				       (SELECT count(*) FROM reports r WHERE r.case_id = c.id) AS open_reports,
				       (SELECT string_agg(x.reason, ' · ' ORDER BY x.n DESC, x.first_at)
				          FROM (SELECT r.reason, count(*) AS n, min(r.created_at) AS first_at
				                  FROM reports r WHERE r.case_id = c.id GROUP BY r.reason) x) AS report_reason,
				       p.sections, p.contact_discord, p.contact_email, o.managed
				  FROM picked JOIN postings p ON p.id = picked.id
				  JOIN orgs o ON o.id = p.org_id
				  LEFT JOIN report_cases c ON c.kind = 'POSTING' AND c.target_id = p.id AND c.status = 'OPEN'
				 ORDER BY open_reports DESC, p.created_at DESC, p.id DESC""".formatted(FILTER_FROM, filter),
				this::row, all.toArray());
	}

	/**
	 * 공고들의 이력 — 처리 기록에서 최신순. 공고 관리 처리(바로가기 postings) + 신고 처리로 숨긴 것
	 * (신고 기각은 공고에 바뀐 게 없어서 뺌)
	 */
	public List<History> history(Collection<UUID> postingIds) {
		if (postingIds.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT target_id, at, action, tone, note, actor_name
				  FROM audit_log
				 WHERE target_type = 'POSTING' AND target_id = ANY (?::text[])
				   AND (link = 'postings' OR tone IN ('hide', 'suspend'))
				 ORDER BY at DESC, id DESC""",
				(rs, i) -> new History(UUID.fromString(rs.getString(1)), instant(rs, "at"), rs.getString(3),
						rs.getString(4), rs.getString(5), rs.getString(6)),
				(Object) postingIds.stream().map(UUID::toString).toArray(String[]::new));
	}

	/** 처리할 공고를 잠금. 없으면 빈 값 (→ 404) */
	public Optional<Target> lock(UUID id) {
		return jdbc.query("""
				SELECT p.id, p.title, o.owner_user_id, p.status, p.hidden_at IS NOT NULL AS hidden
				  FROM postings p JOIN orgs o ON o.id = p.org_id
				 WHERE p.id = ?
				   FOR UPDATE OF p""",
				(rs, i) -> new Target(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
						PostingStatus.valueOf(rs.getString(4)), rs.getBoolean(5)),
				id).stream().findFirst();
	}

	/** 이 공고의 미처리 신고 묶음 (FOR UPDATE) */
	public Optional<UUID> openCase(UUID postingId) {
		return jdbc.queryForList("""
				SELECT id FROM report_cases
				 WHERE kind = 'POSTING' AND target_id = ? AND status = 'OPEN'
				   FOR UPDATE""", UUID.class, postingId).stream().findFirst();
	}

	public void hide(UUID id, String reason) {
		jdbc.update("UPDATE postings SET hidden_at = now(), hidden_reason = ? WHERE id = ?", reason, id);
	}

	/** 숨김만 풂 — status 는 그대로라 숨기기 전 상태 */
	public void unhide(UUID id) {
		jdbc.update("UPDATE postings SET hidden_at = NULL, hidden_reason = NULL WHERE id = ?", id);
	}

	public void close(UUID id) {
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() WHERE id = ?", id);
	}

	/** 공고 삭제 — 지원 · 지원 결과 알림 기록은 DB 가 같이 지움 (ON DELETE CASCADE) */
	public void delete(UUID id) {
		jdbc.update("DELETE FROM postings WHERE id = ?", id);
	}

	private Row row(ResultSet rs, int i) throws SQLException {
		var deadline = rs.getDate("deadline");
		return new Row(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("org"),
				rs.getBoolean("verified"), rs.getString("level"), rs.getString("game"), rs.getString("position"),
				rs.getString("region"), rs.getString("status"), instant(rs, "hidden_at"), rs.getString("hidden_reason"),
				deadline == null ? null : deadline.toLocalDate(), instant(rs, "created_at"), rs.getBoolean("overdue"),
				rs.getLong("views"), rs.getLong("applies"), rs.getObject("case_id", UUID.class),
				rs.getLong("open_reports"), rs.getString("report_reason"), rs.getString("sections"),
				rs.getString("contact_discord"), rs.getString("contact_email"), rs.getBoolean("managed"));
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

}
