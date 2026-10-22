package com.lftall.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 공고 관리 (6-6, #47) 요청 · 응답 — 프론트 src/lib/admin-postings.ts 와 같은 이름 · 모양.
 * 시각은 ISO 8601 (BACKEND.md 10장) — createdAt · hidden.at · history.at, deadline 은 날짜만 ("2026-10-17")
 */
public final class PostingAdminDtos {

	private PostingAdminDtos() {
	}

	/** 이력 한 줄 (처리 기록에서 읽음). tone = hide · close · release, by = "운영자 민지" */
	public record PostingHistory(Instant at, String action, String tone, String note, String by) {
	}

	/** 숨김 정보. by = 마지막으로 숨긴 관리자 (신고 처리로 숨긴 것 포함) */
	public record Hidden(Instant at, String by, String reason) {
	}

	/**
	 * GET /api/admin/postings 한 건. status = OPEN · CLOSED · HIDDEN (숨김이면 prevStatus = 숨기기 전 상태),
	 * game · region = 라벨, org = 구단 이름, applies = 취소 안 된 지원, body = 본문 글을 이어 붙인 것,
	 * contact = "디스코드 xxx · 이메일 yyy", reportId · reportReason = 미처리 신고 묶음 (많은 사유 순),
	 * managed = 운영자가 대신 올린 공고 (#110, 아니면 빠짐) — 수정은 /api/admin/managed-postings/{id}
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminPosting(String postingId, String title, String org, boolean verified, String level,
			String game, String position, String region, String status, String prevStatus, LocalDate deadline,
			Instant createdAt, Boolean overdue, long views, long applies, long openReports, String reportId,
			String reportReason, Hidden hidden, String body, String contact, List<PostingHistory> history,
			Boolean managed) {
	}

	/** hide { reason, message, memo, resolveReports } — message 는 구단에 그대로 보냄 */
	public record HideBody(
			@NotBlank(message = "사유를 골라 주세요") @Size(max = 50, message = "사유는 50자까지입니다") String reason,
			@NotBlank(message = "보낼 안내문을 입력해 주세요") @Size(max = 2000, message = "안내문은 2000자까지입니다") String message,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo,
			boolean resolveReports) {
	}

	/** close { message, memo } */
	public record CloseBody(
			@NotBlank(message = "보낼 안내문을 입력해 주세요") @Size(max = 2000, message = "안내문은 2000자까지입니다") String message,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/** DELETE { memo } — 삭제 사유. 처리 기록에 제목 · 사유만 남아서 필수 */
	public record DeleteBody(
			@NotBlank(message = "삭제 사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자까지입니다") String memo) {
	}

}
