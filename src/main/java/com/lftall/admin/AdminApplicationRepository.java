package com.lftall.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 관리자 지원 내역 읽기 (#175). 취소한 지원 포함, 최근 지원순 */
@Repository
public class AdminApplicationRepository {

	static final int LIST_LIMIT = 500;
	/** 전체 목록 (#177) 최대 건수 */
	static final int SEARCH_LIMIT = 200;

	/** 지원 한 줄 + 공고 제목 · 구단 */
	record Row(UUID id, UUID postingId, String postingTitle, UUID orgId, String orgName, UUID memberId,
			String snapshotJson, String message, String status, String memo, Instant appliedAt, Instant canceledAt,
			String answersJson, Instant answersPurgedAt, Instant orgViewedAt) {
	}

	private static final String SELECT = """
			SELECT a.id, a.posting_id, p.title, o.id AS org_id, o.name AS org_name, a.player_user_id,
			       a.snapshot, a.message, a.status, a.memo, a.applied_at, a.canceled_at, a.answers, a.answers_purged_at,
			       a.org_viewed_at
			  FROM applications a
			  JOIN postings p ON p.id = a.posting_id
			  JOIN orgs o ON o.id = p.org_id
			""";

	private final JdbcTemplate jdbc;

	public AdminApplicationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public boolean memberExists(UUID userId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM users WHERE id = ? AND status <> 'DELETED')", Boolean.class, userId));
	}

	public boolean postingExists(UUID postingId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM postings WHERE id = ?)", Boolean.class, postingId));
	}

	public List<Row> byMember(UUID userId) {
		return jdbc.query(SELECT + " WHERE a.player_user_id = ? ORDER BY a.applied_at DESC, a.id DESC LIMIT "
				+ LIST_LIMIT, this::map, userId);
	}

	public List<Row> byPosting(UUID postingId) {
		return jdbc.query(SELECT + " WHERE a.posting_id = ? ORDER BY a.applied_at DESC, a.id DESC LIMIT "
				+ LIST_LIMIT, this::map, postingId);
	}

	/**
	 * 전체 목록 (#177). q = 닉네임(지원 시점) · 공고 제목 · 구단 이름 일부,
	 * status = REVIEW · HOLD · PASS · FAIL (취소 안 한 것만) · CANCELED (취소한 것만). 최근 지원순 SEARCH_LIMIT 건
	 */
	public List<Row> search(String q, String status) {
		var where = new ArrayList<String>();
		var args = new ArrayList<Object>();
		if (q != null) {
			String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			where.add("(a.snapshot->>'nickname' ILIKE ? OR p.title ILIKE ? OR o.name ILIKE ?)");
			args.add(like);
			args.add(like);
			args.add(like);
		}
		if ("CANCELED".equals(status)) {
			where.add("a.canceled_at IS NOT NULL");
		}
		else if (status != null) {
			where.add("a.canceled_at IS NULL AND a.status = ?");
			args.add(status);
		}
		String filter = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
		return jdbc.query(SELECT + filter + " ORDER BY a.applied_at DESC, a.id DESC LIMIT " + SEARCH_LIMIT, this::map,
				args.toArray());
	}

	public Optional<Row> find(UUID applicationId) {
		return jdbc.query(SELECT + " WHERE a.id = ?", this::map, applicationId).stream().findFirst();
	}

	/** 이 파일(주소)을 FILE 답으로 낸 지원 — 처리 기록 대상. 없으면 빈 값 (지원서에 없는 파일은 안 열어 줌) */
	public Optional<Row> findByApplyFile(String url) {
		return jdbc.query(SELECT + """
				 WHERE a.answers IS NOT NULL
				   AND EXISTS (SELECT 1 FROM jsonb_array_elements(a.answers) e
				                WHERE e->>'type' = 'FILE' AND e->'values' @> jsonb_build_array(?::text))
				 ORDER BY a.applied_at DESC LIMIT 1""", this::map, url).stream().findFirst();
	}

	private Row map(ResultSet rs, int i) throws SQLException {
		return new Row(rs.getObject("id", UUID.class), rs.getObject("posting_id", UUID.class), rs.getString("title"),
				rs.getObject("org_id", UUID.class), rs.getString("org_name"),
				rs.getObject("player_user_id", UUID.class), rs.getString("snapshot"), rs.getString("message"),
				rs.getString("status"), rs.getString("memo"), instant(rs, "applied_at"), instant(rs, "canceled_at"),
				rs.getString("answers"), instant(rs, "answers_purged_at"), instant(rs, "org_viewed_at"));
	}

	private static Instant instant(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

}
