package com.lftall.report;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 신고 요청 · 응답 모양 — 프론트 src/lib/admin-reports.ts (ReportCase · ReportEntry) · api.ts (submitReport ·
 * resolveReport · dismissReport) 와 필드 이름을 같게. 시간은 ISO UTC (BACKEND.md 10장)
 */
public final class ReportDtos {

	private ReportDtos() {
	}

	// ─────────── 사용자 ───────────

	/** POST /api/reports. kind = 공고 · 프로필 · 구단 · 모집 (코드 POSTING · PROFILE · ORG · RECRUIT 도 받음) */
	public record ReportBody(
			@NotBlank(message = "신고 대상을 골라 주세요") String kind,
			@NotBlank(message = "신고 대상을 골라 주세요") String targetId,
			@NotBlank(message = "신고 사유를 골라 주세요") String reason,
			@Size(max = 1000, message = "내용은 1000자까지 적을 수 있습니다") String text) {
	}

	/** GET /api/reports/mine → { reported } */
	public record MyReportStatus(boolean reported) {
	}

	// ─────────── 관리자 ───────────

	/** POST /api/admin/reports/{id}/resolve. suspendDays 는 SUSPEND 일 때만 (3 · 7 · 30 · PERM) */
	public record ResolveBody(
			@NotBlank(message = "처리 방법을 골라 주세요") String action,
			String suspendDays,
			@NotBlank(message = "작성자에게 보낼 안내를 적어 주세요")
			@Size(max = 2000, message = "안내는 2000자까지 적을 수 있습니다") String ownerMessage,
			@Size(max = 1000, message = "메모는 1000자까지 적을 수 있습니다") String memo) {
	}

	/** POST /api/admin/reports/{id}/dismiss { memo } */
	public record DismissBody(@Size(max = 1000, message = "메모는 1000자까지 적을 수 있습니다") String memo) {
	}

	public record Snapshot(List<String> tags, String body) {
	}

	/** ReportEntry. by = 신고자 닉네임 (구단은 구단명) */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ReportEntry(String by, String reason, Instant at, String text) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record OwnerStat(String k, String v, Boolean danger) {
	}

	/**
	 * ReportCase. reportId = 묶음 id (resolve · dismiss 의 {id}), kind = 한글 표기.
	 * action · decidedBy · decidedAt · decisionNote 는 처리된 묶음만
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ReportCase(String reportId, String kind, String targetId, String targetHref, boolean urgent,
			String status, String target, String owner, String ownerMeta, Instant firstAt, Snapshot snapshot,
			List<String> flagged, List<ReportEntry> reports, List<OwnerStat> ownerStats, String action,
			String decidedBy, Instant decidedAt, String decisionNote) {
	}

}
