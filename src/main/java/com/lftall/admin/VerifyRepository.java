package com.lftall.admin;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.lftall.common.ReviewStatus;

/** 구단 인증 심사 (V3 org_verifications · org_verification_docs) */
@Repository
public class VerifyRepository {

	/** 목록 한 줄 재료. prev* = 같은 구단의 바로 전 반려 (재제출일 때 history) */
	public record Row(UUID id, UUID orgId, String orgName, List<String> games, String level, String region,
			Instant submittedAt, String applicantEmail, String status, boolean resubmit, String factsJson,
			String deciderLevel, String deciderName, Instant decidedAt, String decisionNote, Instant prevDecidedAt,
			List<String> prevReasons, String prevDeciderLevel, String prevDeciderName) {
	}

	public record Doc(UUID verificationId, UUID docId, String type, int pages, UUID uploadId, String contentType,
			long sizeBytes) {
	}

	/** 처리할 때 알림 · 처리 기록 재료 */
	public record Target(UUID id, UUID orgId, String orgName, UUID ownerUserId, ReviewStatus status) {
	}

	private final JdbcTemplate jdbc;
	private final NamedParameterJdbcTemplate named;

	public VerifyRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.named = new NamedParameterJdbcTemplate(jdbc);
	}

	/** status 가 null 이면 전체. 최신 제출순 */
	public List<Row> list(String status) {
		return jdbc.query("""
				SELECT v.id, v.org_id, o.name, o.games, o.level, o.region, v.submitted_at, v.applicant_email,
				       v.status, v.resubmit, v.facts::text, a.level, a.name, v.decided_at, v.decision_note,
				       p.decided_at, p.reject_reasons, p.level, p.name
				  FROM org_verifications v
				  JOIN orgs o ON o.id = v.org_id
				  LEFT JOIN admin_accounts a ON a.id = v.decided_by
				  LEFT JOIN LATERAL (
				        SELECT pv.decided_at, pv.reject_reasons, pa.level, pa.name
				          FROM org_verifications pv
				          LEFT JOIN admin_accounts pa ON pa.id = pv.decided_by
				         WHERE pv.org_id = v.org_id AND pv.status = 'REJECTED' AND pv.submitted_at < v.submitted_at
				         ORDER BY pv.submitted_at DESC
				         LIMIT 1) p ON v.resubmit
				 WHERE (?::text IS NULL OR v.status = ?)
				 ORDER BY v.submitted_at DESC
				""", this::row, status, status);
	}

	public List<Doc> docs(Collection<UUID> verificationIds) {
		if (verificationIds.isEmpty()) {
			return List.of();
		}
		return named.query("""
				SELECT d.verification_id, d.id, d.doc_type, d.pages, u.id, u.content_type, u.size_bytes
				  FROM org_verification_docs d
				  JOIN uploads u ON u.id = d.upload_id
				 WHERE d.verification_id IN (:ids)
				 ORDER BY d.id
				""", new MapSqlParameterSource("ids", verificationIds),
				(rs, i) -> new Doc(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
						rs.getInt(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getLong(7)));
	}

	/** 처리 대상 (FOR UPDATE — 두 관리자가 동시에 눌러도 한 번만) */
	public Optional<Target> lock(UUID id) {
		return jdbc.query("""
				SELECT v.id, v.org_id, o.name, o.owner_user_id, v.status
				  FROM org_verifications v JOIN orgs o ON o.id = v.org_id
				 WHERE v.id = ? FOR UPDATE OF v""",
				(rs, i) -> new Target(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
						rs.getObject(4, UUID.class), ReviewStatus.valueOf(rs.getString(5))), id).stream().findFirst();
	}

	public void approve(UUID id, UUID adminId, String note) {
		jdbc.update("""
				UPDATE org_verifications SET status = 'APPROVED', decided_by = ?, decided_at = now(), decision_note = ?
				 WHERE id = ?""", adminId, note, id);
	}

	public void reject(UUID id, UUID adminId, String note, List<String> reasons, boolean allowResubmit) {
		jdbc.update("""
				UPDATE org_verifications SET status = 'REJECTED', decided_by = ?, decided_at = now(), decision_note = ?,
				       reject_reasons = ?::text[], allow_resubmit = ?
				 WHERE id = ?""", adminId, note, "{" + String.join(",", reasons.stream().map(VerifyRepository::pgQuote).toList()) + "}",
				allowResubmit, id);
	}

	/** 인증 배지 — 이미 있으면 처음 받은 시각 그대로 */
	public void markOrgVerified(UUID orgId) {
		jdbc.update("UPDATE orgs SET verified = true, verified_at = coalesce(verified_at, now()) WHERE id = ?", orgId);
	}

	/** 관리자 표시 시간대 (users.timezone) */
	public String timezone(UUID userId) {
		return jdbc.queryForObject("SELECT timezone FROM users WHERE id = ?", String.class, userId);
	}

	private Row row(ResultSet rs, int i) throws SQLException {
		return new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), strings(rs.getArray(4)),
				rs.getString(5), rs.getString(6), instant(rs.getTimestamp(7)), rs.getString(8), rs.getString(9),
				rs.getBoolean(10), rs.getString(11), rs.getString(12), rs.getString(13), instant(rs.getTimestamp(14)),
				rs.getString(15), instant(rs.getTimestamp(16)), strings(rs.getArray(17)), rs.getString(18),
				rs.getString(19));
	}

	private static List<String> strings(Array a) throws SQLException {
		return a == null ? List.of() : List.of((String[]) a.getArray());
	}

	private static Instant instant(Timestamp t) {
		return t == null ? null : t.toInstant();
	}

	/** text[] 리터럴 한 칸 — 따옴표 · 역슬래시 이스케이프 */
	private static String pgQuote(String s) {
		return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

}
