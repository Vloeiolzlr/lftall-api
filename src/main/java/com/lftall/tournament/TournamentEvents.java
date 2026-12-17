package com.lftall.tournament;

import java.util.Collection;
import java.util.UUID;

/**
 * 대회 게시판에서 생긴 일 (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 TournamentNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class TournamentEvents {

	private TournamentEvents() {
	}

	/** 승인 → 등록자 (NOTICE, 회원 스위치대로) */
	public record Approved(UUID userId, UUID id, String title, UUID actor) {
	}

	/** 반려 → 등록자 (사유 포함, 스위치 무시 사이트 + DM + 이메일). 고쳐서 다시 내면 다시 검토 */
	public record Rejected(UUID userId, UUID id, String title, String reason, UUID actor) {
	}

	/** 관리자 숨김 · 해제 → 등록자 (숨김은 스위치 무시) */
	public record Hidden(UUID userId, UUID id, String title, boolean hidden, String reason, UUID actor) {
	}

	/** 관리자 삭제 → 등록자 (글이 없어서 대회 게시판으로) */
	public record Deleted(UUID userId, String title, String reason, UUID actor) {
	}

	/** 제보로 대회 글을 씀 → 제보한 회원 (#150) */
	public record TipUsed(UUID userId, UUID tournamentId, String title, UUID actor) {
	}

	/** 제보를 닫음 (중복 · 가짜 등) → 제보한 회원 (#150) */
	public record TipClosed(UUID userId, String reason, UUID actor) {
	}

	/**
	 * 관리자 확인이 필요한 대회 글 → 활성 관리자 전원 (2026-12-02 결정: 사이드바 배지 + 디스코드 DM).
	 * 스위치 무시하고 DM 만 (이메일 없음), 디스코드를 연결한 관리자에게만 감. 관리자 알림은 한국어만 (L-4)
	 */
	public record NeedsReview(Collection<UUID> adminUserIds, String title, String what, UUID actor) {
	}

}
