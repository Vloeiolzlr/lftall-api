package com.lftall.application;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.application.ApplyQuestions.Answer;
import com.lftall.application.ApplyQuestions.StoredAnswer;

/**
 * 지원 요청 · 응답 모양 — 프론트 src/lib/applications.ts 의 ApplicationItem · ApplicationNotice,
 * src/lib/api.ts 의 MyApplication · applyToPosting · setApplicationStatus 와 필드 이름 · 선택 여부를 같게.
 * 시각(appliedAt · at)은 UTC ISO 8601 ("2026-10-12T04:20:15Z") — BACKEND.md 10장 (2026-10-12 결정)
 */
public final class ApplicationDtos {

	private ApplicationDtos() {
	}

	/**
	 * POST /api/postings/{id}/applications 요청 { message, answers?, consent?, position? }.
	 * 공고에 질문이 있으면 answers 와 consent: true(구단에 답변 제공 동의)가 필요 (#102)
	 * position = 지원 포지션 (#121). 공고 포지션이 2개 이상이면 필수, 하나면 빼도 그 포지션
	 */
	public record ApplyRequest(String message, List<Answer> answers, Boolean consent, String position) {
	}

	/**
	 * POST /api/postings/{id}/applications/guest — 비회원 지원 (#231). 구단 질문 답 + 동의만.
	 * position = 공고 포지션이 여러 개일 때 고른 것 (회원 지원과 같음). 지원 메시지는 없음
	 */
	public record GuestApplyRequest(List<Answer> answers, Boolean consent, String position) {
	}

	/** POST 응답 { applicationId, appliedAt } */
	public record Applied(String applicationId, Instant appliedAt) {
	}

	/**
	 * GET /api/postings/{id}/applications/me — MyApplication (status 는 타입에 없어서 안 보냄).
	 * answers = 내가 낸 지원서 답 (질문 없는 공고였거나 지웠으면 빠짐)
	 * appliedPosition = 지원 포지션 (#121, 그 전 지원은 빠짐)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record MyApplication(String applicationId, Instant appliedAt, String message, List<StoredAnswer> answers,
			String appliedPosition) {
	}

	/** ApplicationNotice { kind: PASS | FAIL, at } — 선수에게 보낸 결과 알림 한 건 */
	public record Notice(String kind, Instant at) {
	}

	/**
	 * GET /api/org/postings/{id}/applications 의 한 줄 — ApplicationItem.
	 * 닉네임 ~ 지역은 지원 시점 스냅샷, email · discord 는 지금 값. discord(미연결) · memo(없음)는 빠짐.
	 * answers = 지원서 답 (질문 순서, 질문 글은 지원 당시 것 · 파일은 /api/applications/files/{id} 주소).
	 * 공고 마감 90일 뒤 답을 지우면 answers 는 빠지고 answersPurgedAt 이 들어감 (#102)
	 * appliedPosition = 지원 포지션 (#121, 그 전 지원은 빠짐). position 은 선수 프로필의 주 포지션
 * guest = 비회원 지원 (#231): 프로필 · 연락처가 없어서 답(answers) · 지원 포지션 · 상태 · 메모만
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
			List<Notice> notices,
			List<StoredAnswer> answers,
			Instant answersPurgedAt,
			String appliedPosition,
			Boolean guest) {       // 비회원 지원이면 true (#231) — 닉네임 ~ 디스코드 · notices 는 빠짐. 회원이면 빠짐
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
