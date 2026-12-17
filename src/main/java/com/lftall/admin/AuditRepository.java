package com.lftall.admin;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 처리 기록 읽기 (V6 audit_log). 쓰기는 AuditLog 하나뿐이고 수정 · 삭제는 없음 (DB 트리거도 거절).
 * from 이 있으면 그 시각부터 — 월별 파티션이라 기간을 주면 그 달들만 읽음
 */
@Repository
public class AuditRepository {

	public record Row(UUID id, Instant at, String actor, String action, String tone, String target, String note,
			String ip, String link) {
	}

	/** 거르기 — 모두 선택 (null = 전체). q 는 처리 이름 · 대상 · 메모 일부 (대소문자 무시) */
	public record Filter(Instant from, String category, String actor, String q, UUID adminId) {
	}

	private final JdbcTemplate jdbc;

	public AuditRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 최신순 limit 건 */
	public List<Row> find(Filter f, int limit) {
		var where = new ArrayList<String>();
		var args = new ArrayList<Object>();
		if (f.from() != null) {
			where.add("at >= ?");
			args.add(Timestamp.from(f.from()));
		}
		if (f.category() != null) {
			where.add("category = ?");
			args.add(f.category());
		}
		if (f.actor() != null) {
			where.add("actor_name = ?");
			args.add(f.actor());
		}
		if (f.adminId() != null) {
			where.add("admin_id = ?");
			args.add(f.adminId());
		}
		if (f.q() != null) {
			String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			where.add("(action ILIKE ? OR target_label ILIKE ? OR note ILIKE ?)");
			args.add(like);
			args.add(like);
			args.add(like);
		}
		args.add(limit);
		return jdbc.query("""
				SELECT id, at, actor_name, action, tone, target_label, note, host(ip) AS ip, link
				  FROM audit_log
				""" + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where)) + """

				 ORDER BY at DESC, id DESC
				 LIMIT ?""", (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getTimestamp("at").toInstant(),
				rs.getString("actor_name"), rs.getString("action"), rs.getString("tone"), rs.getString("target_label"),
				rs.getString("note"), rs.getString("ip"), rs.getString("link")), args.toArray());
	}

	/** 처리 기록 한 줄 (AuditLog.write, #217). adminId = null 이면 자동 처리 */
	public void insert(UUID adminId, String actorName, AuditLog.Entry e, String ip) {
		jdbc.update("""
				INSERT INTO audit_log (admin_id, actor_name, action, category, tone, target_type, target_id,
				                       target_label, note, ip, link)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::inet, ?)
				""", adminId, actorName, e.action(),
				e.category().name(), e.tone().name(), e.targetType(), e.targetId(),
				e.targetLabel() == null ? "" : e.targetLabel(), e.note() == null ? "" : e.note(), ip, e.link());
	}

}
