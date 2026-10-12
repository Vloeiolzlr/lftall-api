package com.lftall.application;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 지원 요청 · 응답 모양 — 프론트 src/lib/applications.ts 의 ApplicationItem · ApplicationNotice,
 * src/lib/api.ts 의 MyApplication · applyToPosting · setApplicationStatus 와 필드 이름 · 선택 여부를 같게.
 * 시각(appliedAt · at)은 UTC ISO 8601 ("2026-10-12T04:20:15Z") — BACKEND.md 10장 (2026-10-12 결정)
 */
public final class ApplicationDtos {

	private ApplicationDtos() {
	}

	/** POST /api/postings/{id}/applications 요청 { message } */
	public record ApplyRequest(String message) {
	}

	/** POST 응답 { applicationId, appliedAt } */
	public record Applied(String applicationId, Instant appliedAt) {
	}

	/** GET /api/postings/{id}/applications/me — MyApplication (status 는 타입에 없어서 안 보냄) */
	public record MyApplication(String applicationId, Instant appliedAt, String message) {
	}

	/** ApplicationNotice { kind: PASS | FAIL, at } — 선수에게 보낸 결과 알림 한 건 */
	public record Notice(String kind, Instant at) {
	}

	/**
	 * GET /api/org/postings/{id}/applications 의 한 줄 — ApplicationItem.
	 * 닉네임 ~ 지역은 지원 시점 스냅샷, email · discord 는 지금 값. discord(미연결) · memo(없음)는 빠짐
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ApplicationItem(
			String applicationId,
			String playerId,
			String nickname,
			String level,          // PRO · AMATEUR
			String gameTitle,      // "오버워치 2"
			String position,       // 스태프 공고면 스태프 직무
			String currentTier,    // 스태프 공고면 스태프 경력
			String region,         // "한국"
			Instant appliedAt,
			String message,
			String email,
			String discord,
			String status,         // REVIEW · HOLD · PASS · FAIL
			String memo,
			List<Notice> notices) {
	}

	/** PATCH 요청 { status } */
	public record StatusRequest(String status) {
	}

	/** PATCH 응답 { notified } — 이번에 알림을 안 보냈으면 null (빠지지 않고 "notified": null) */
	public record Notified(Notice notified) {
	}

	/** PUT …/memo 요청 { memo } */
	public record MemoRequest(String memo) {
	}

}
