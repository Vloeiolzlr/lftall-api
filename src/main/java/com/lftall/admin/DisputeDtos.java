package com.lftall.admin;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 대전 분쟁 판정 (6-4, #43) 요청 · 응답 — 프론트 src/lib/admin-disputes.ts 와 같은 이름 · 모양.
 * 시각은 ISO 8601 (BACKEND.md 10장) — when · opened · at · decidedAt
 */
public final class DisputeDtos {

	private DisputeDtos() {
	}

	/**
	 * 분쟁 한쪽 팀. meta = 리그 이름 (배치 중이면 "배치 중"), rating = 지금 레이팅,
	 * score = 그 팀 기준 입력 스코어 ("미입력") · 노쇼면 "노쇼 신고" / "소명" / "응답 없음",
	 * at = 입력 · 신고 · 소명 시각 (없으면 ""), memo = 노쇼 신고 글 · 소명 글
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record DisputeSide(String tag, String name, String meta, int rating, String score, String at,
			List<String> shots, String memo) {
	}

	/**
	 * GET /api/admin/clan-war-disputes 한 건. 결과 불일치 = 경기의 두 팀, 노쇼 = a 신고한 팀 · b 신고당한 팀.
	 * notes = [표시 "!" · "✓" · "·", 톤 danger · accent · dim, 문구], promo 는 승강전일 때만,
	 * decidedAt · decision 은 판정된 것만 (decision = "운영자 민지 · BSB 3 : 1 승 · 사유")
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ClanWarDispute(String id, String kind, String status, String game, String format, Instant when,
			Instant opened, Boolean promo, DisputeSide a, DisputeSide b, List<List<String>> notes, Instant decidedAt,
			String decision) {
	}

	/** POST /api/admin/clan-war-disputes/{id}/decide — outcome A · B · VOID, score 는 이긴 팀 기준 (결과 불일치만) */
	public record DecideBody(@NotBlank String outcome, String score,
			@NotBlank @Size(min = 2, max = 500) String reason) {
	}

}
