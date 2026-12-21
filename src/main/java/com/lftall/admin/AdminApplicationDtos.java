package com.lftall.admin;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.application.ApplyQuestions.StoredAnswer;

/**
 * 관리자 지원 내역 (#175) — 프론트 src/lib/admin-applications.ts 의 AdminApplication · AdminApplicationDetail.
 * 시각은 UTC ISO 8601. 닉네임 · 게임 · 포지션은 지원 시점 스냅샷, 공고 제목 · 구단 이름은 지금 값.
 * 취소한 지원도 나옴 (canceledAt). 취소하면 지원서 답은 바로 지워짐 → answers 빠지고 answersPurgedAt
 */
public final class AdminApplicationDtos {

	private AdminApplicationDtos() {
	}

	/**
	 * 목록 한 줄 (GET /api/admin/members/{id}/applications · /api/admin/postings/{id}/applications).
	 * memberId = 지원한 회원 (users.id, 회원 관리의 memberId), playerId = 선수 프로필 id
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminApplication(
			String applicationId,
			String postingId,
			String postingTitle,
			String orgId,
			String orgName,
			String memberId,
			String playerId,
			String nickname,
			String gameTitle,      // "오버워치 2"
			String appliedPosition,
			Instant appliedAt,
			String status,         // REVIEW · HOLD · PASS · FAIL
			Instant canceledAt,
			String message,
			Instant orgViewedAt,   // 구단이 지원자 화면에서 처음 본 시각 (#181). 없으면 아직 안 봄 (그 전 지원은 기록 없음)
			Boolean guest) {       // 비회원 지원이면 true (#231) — memberId · playerId · nickname · gameTitle 빠짐. 회원이면 빠짐
	}

	/**
	 * GET /api/admin/applications/{id} — 목록 한 줄 + 지원서 답 · 구단 메모. 열 때마다 처리 기록에 "지원서 열람".
	 * answers 의 파일 주소는 관리자용 /api/admin/applications/files/{uploadId} 로 바꿔서 줌
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminApplicationDetail(
			AdminApplication application,
			List<StoredAnswer> answers,
			Instant answersPurgedAt,
			String memo) {
	}

}
