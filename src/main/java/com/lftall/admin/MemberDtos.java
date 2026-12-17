package com.lftall.admin;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.player.PlayerDtos.PlayerProfile;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 회원 관리 (6-5, #45) 요청 · 응답 — 프론트 src/lib/admin-members.ts 와 같은 이름 · 모양.
 * 시각은 ISO 8601 (BACKEND.md 10장) — joinedAt · lastSeenAt · suspend.until · withdrawRequestedAt · history.at
 */
public final class MemberDtos {

	private MemberDtos() {
	}

	/** 이력 한 줄. action = "경고" · "정지 7일" · "영구 정지" · "정지 해제" · "탈퇴 처리", tone = warn · suspend · release · neutral, by = "운영자 민지" · "자동" */
	public record MemberHistory(Instant at, String action, String tone, String note, String by) {
	}

	/** 정지 중일 때. until 은 영구면 없음, expiresToday 는 오늘(한국 날짜) 끝날 때만 true */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Suspend(String days, Instant until, String reason, String by, Boolean expiresToday) {
	}

	/**
	 * GET /api/admin/members 한 명. memberId = 회원 id, profileId = 공개 화면 id (선수 /players/{id} · 구단
	 * /orgs/{id}, 없으면 빠짐), name = 선수 닉네임 / 구단 이름,
	 * loginMethod = "구글" · "디스코드" · "이메일", discord = 연결된 아이디 또는 "미연결", verified 는 구단만,
	 * postings = 구단 공고 / 선수 모집 글 + 대전 게시판 글, applies = 선수 지원 (취소 제외)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Member(String memberId, String profileId, String name, String role, String email, String status, Instant joinedAt,
			Instant lastSeenAt, String loginMethod, String discord, Boolean verified, long postings, long applies,
			long reportsReceived, int warns, Suspend suspend, Instant withdrawRequestedAt,
			List<MemberHistory> history, List<MemberAlert> alerts) {
	}

	/** 알림 스위치 하나 (#106) — alertId = 설정 화면의 종류 (APPLY · RESULT · WAR · POSTING · NOTICE · REPORT), 기본값 + 회원이 바꾼 값 */
	public record MemberAlert(String alertId, boolean email, boolean dm) {
	}

	/** warn { reason, message, memo } — message 는 회원에게 그대로 보냄 */
	public record WarnBody(
			@NotBlank(message = "사유를 골라 주세요") @Size(max = 50, message = "사유는 50자까지입니다") String reason,
			@NotBlank(message = "보낼 안내문을 입력해 주세요") @Size(max = 2000, message = "안내문은 2000자까지입니다") String message,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/** suspend { days, reason, message, memo } — days = 3 · 7 · 30 · PERM */
	public record SuspendBody(
			@NotBlank(message = "정지 기간을 골라 주세요") String days,
			@NotBlank(message = "사유를 골라 주세요") @Size(max = 50, message = "사유는 50자까지입니다") String reason,
			@NotBlank(message = "보낼 안내문을 입력해 주세요") @Size(max = 2000, message = "안내문은 2000자까지입니다") String message,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/**
	 * GET · PATCH /api/admin/members/{id}/profile 응답 (#100). kind = PLAYER 면 player, ORG 면 org 만 (본인이 보는 모양 그대로).
	 * orgHidden = 숨긴 구단일 때만 (#193)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record MemberProfile(String kind, PlayerProfile player, OrgProfile org, OrgHidden orgHidden) {
	}

	/** 운영팀이 숨긴 구단 (#193) — 숨겼을 때만 MemberProfile.orgHidden 에 들어감. reason 은 신고로 숨긴 경우 신고 사유 */
	public record OrgHidden(Instant hiddenAt, String reason) {
	}

	/** POST /api/admin/members/{id}/org/hide { reason, memo? } (#193) — 사유는 구단 주인 알림 · /api/orgs/me 에 그대로 */
	public record OrgHideBody(
			@NotBlank(message = "숨기는 사유를 입력해 주세요") @Size(max = 200, message = "사유는 200자까지입니다") String reason,
			@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/**
	 * PATCH /api/admin/members/{id}/profile { reason, player?, org? } (#100) — 사유는 처리 기록 · 회원 알림에 남음.
	 * player = 선수 PATCH /api/players/{id} 와 같은 칸 (보낸 키만), org = 구단 수정 OrgForm 그대로
	 */
	public record ProfileEditBody(
			@NotBlank(message = "수정 사유를 입력해 주세요") @Size(max = 200, message = "사유는 200자까지입니다") String reason,
			@Valid PlayerPatch player,
			OrgForm org) {
	}

	/** POST /api/admin/members/{id}/role { role, reason } (#144) — role = PLAYER | ORG | HOST, 사유는 처리 기록 · 회원 알림에 남음 */
	public record RoleBody(
			@NotBlank(message = "바꿀 역할을 골라 주세요") String role,
			@NotBlank(message = "변경 사유를 입력해 주세요") @Size(max = 200, message = "사유는 200자까지입니다") String reason) {
	}

}
