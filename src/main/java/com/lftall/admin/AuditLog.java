package com.lftall.admin;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;

/**
 * 처리 기록 (V6 audit_log) 남기기 — 모든 관리자 처리가 부름. INSERT 만 있음 (BACKEND.md: 수정 · 삭제 API 금지,
 * DB 트리거도 UPDATE · DELETE · TRUNCATE 를 거절). 처리와 같은 트랜잭션이라 처리가 취소되면 기록도 안 남음.
 * 파티션은 PartitionJob 이 매일 3달 앞까지 만듦.
 */
@Component
public class AuditLog {

	/** 종류 — 처리 기록 화면의 거르기 (admin-audit.ts AuditKind) */
	public enum Category { REVIEW, CONTENT, SANCTION, IRREVERSIBLE, SITE, ADMIN }

	/** 화면 색 (admin.ts AuditTone) */
	public enum Tone { approve, reject, suspend, hide, banner }

	/**
	 * 한 줄. action = 화면에 보이는 처리 이름 ("승인" · "반려" · "정지 7일" …),
	 * targetLabel = "구단 인증 · Busan Barrier", link = 바로가기 /admin/{link}
	 */
	public record Entry(String action, Category category, Tone tone, String targetType, String targetId,
			String targetLabel, String note, String link) {
	}

	private final JdbcTemplate jdbc;

	public AuditLog(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** admin = null 이면 자동 처리 (actor "자동 처리") */
	@Transactional(propagation = Propagation.MANDATORY)
	public void write(Admin admin, Entry e, String ip) {
		jdbc.update("""
				INSERT INTO audit_log (admin_id, actor_name, action, category, tone, target_type, target_id,
				                       target_label, note, ip, link)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::inet, ?)
				""", admin == null ? null : admin.id(), admin == null ? "자동 처리" : admin.actorName(), e.action(),
				e.category().name(), e.tone().name(), e.targetType(), e.targetId(),
				e.targetLabel() == null ? "" : e.targetLabel(), e.note() == null ? "" : e.note(), ip, e.link());
	}

}
