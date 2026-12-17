package com.lftall.admin;

import java.util.Collection;
import java.util.UUID;

import com.lftall.auth.User.Role;

/**
 * 관리자가 처리한 일 (심사 · 신고 · 회원 · 공고 · 구단) (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 AdminNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class AdminEvents {

	private AdminEvents() {
	}

	/** 구단 인증 승인 · 반려 → 구단 담당자 (NOTICE). 반려 본문 = 관리자가 보낸 안내문 그대로 */
	public record OrgVerificationDecided(UUID orgOwnerUserId, boolean approved, String message, UUID actor) {
	}

	/**
	 * 클랜 심사 승인 · 반려 → 클랜장 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #39).
	 * addTeam = 게임 팀 추가 신청, 반려 본문 = 관리자가 보낸 안내문 그대로
	 */
	public record ClanReviewDecided(UUID leaderUserId, UUID clanId, String tag, String name, boolean addTeam, boolean approved, String message, UUID actor) {
	}

	/**
	 * 신고 처리(숨김 · 경고 · 정지) → 대상 주인 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #41).
	 * 본문 = 관리자가 보낸 안내문 그대로, 숨긴 대상도 주인은 볼 수 있어서 대상 페이지로
	 */
	public record ReportActionTaken(UUID ownerUserId, String href, String label, String message, UUID actor) {
	}

	/** 처리 · 기각 → 그 묶음의 신고자 모두 (REPORT). 어떤 제재인지는 안 알림, 숨긴 대상은 404 라서 알림 목록으로 */
	public record ReportDecided(Collection<UUID> reporters, String label, boolean resolved, UUID actor) {
	}

	/** 경고 · 정지 → 회원. 관리자가 쓴 안내문 그대로. days = null 이면 경고, "PERM" 이면 영구 */
	public record MemberSanctioned(UUID userId, String days, String message, UUID actor) {
	}

	/** 경고가 쌓여 자동 정지 → 회원 */
	public record MemberAutoSuspended(UUID userId, int warns, String days) {
	}

	/** 운영팀이 프로필을 고침 → 회원 (#100). 사유 그대로, 디스코드 · 이메일은 회원 알림 설정대로 */
	public record MemberProfileEdited(UUID userId, boolean org, String reason, UUID actor) {
	}

	/** 정지 해제 (관리자 · 기간 만료) → 회원. actor = null 이면 자동 */
	public record MemberReleased(UUID userId, UUID actor) {
	}

	/** 운영팀 탈퇴 처리 → 회원 (로그인은 못 하니 사실상 DM · 이메일) */
	public record MemberWithdrawn(UUID userId, UUID actor) {
	}

	/** 운영팀이 역할을 바꿈 → 회원 (#144). 세션이 끊겨서 DM · 이메일로도 (스위치 무시), 다시 로그인하면 새 역할 첫 화면 */
	public record MemberRoleChanged(UUID userId, String label, Role role, String reason, UUID actor) {
	}

	/**
	 * 관리자 숨김 · 강제 마감 → 구단 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #47).
	 * 본문 = 관리자가 보낸 안내문 그대로, 숨긴 공고도 구단은 볼 수 있어서 공고 페이지로
	 */
	public record PostingModerated(UUID orgOwnerUserId, UUID postingId, String title, boolean hidden, String message, UUID actor) {
	}

	/** 숨김 해제 → 구단 */
	public record PostingUnhidden(UUID orgOwnerUserId, UUID postingId, String title, UUID actor) {
	}

	/** 삭제 → 구단 (공고가 없어서 구단 관리로). 지원자에게는 안 보냄 */
	public record PostingDeleted(UUID orgOwnerUserId, String title, UUID actor) {
	}

	/** 관리자 구단 숨김 · 다시 보이기 → 구단 주인 (#193). 숨김은 스위치 무시 (사이트 + DM + 이메일) */
	public record OrgHidden(UUID ownerUserId, boolean hidden, String reason, UUID actor) {
	}

}
