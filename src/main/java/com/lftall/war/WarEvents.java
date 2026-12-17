package com.lftall.war;

import java.time.Instant;
import java.util.UUID;

/**
 * 클랜대전에서 생긴 일 (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 WarNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class WarEvents {

	private WarEvents() {
	}

	/** 경기가 잡힘 → 양쪽 (WAR) */
	public record Scheduled(UUID warId, UUID actor) {
	}

	/** 한쪽이 결과를 먼저 넣음 → 상대 (WAR) */
	public record Reported(UUID warId, UUID reporterTeam, UUID actor) {
	}

	/** 결과 확정 (양쪽 일치 · 48시간 자동 · 노쇼 몰수) → 양쪽 (WAR) */
	public record Confirmed(UUID warId, UUID actor, boolean forfeit) {
	}

	/** 두 팀 결과가 다름 → 양쪽 (WAR) */
	public record Disputed(UUID warId, UUID actor) {
	}

	/**
	 * 운영팀 분쟁 판정 (6-4) → 양쪽 (WAR). 판정 사유는 두 팀 모두에게 보임 (관리자가 쓴 글 그대로).
	 * voided = 무효 (경기 취소), noShow = 노쇼 분쟁 (무효면 "신고 기각", 승패면 몰수)
	 */
	public record Judged(UUID warId, boolean voided, boolean noShow, String reason, UUID actor) {
	}

	/** 일정 변경 · 취소 요청 → 상대 (WAR). type = RESCHEDULE · CANCEL. note = 요청한 팀이 쓴 글 그대로 */
	public record ChangeRequested(UUID warId, UUID byTeam, WarRequestType type, Instant proposedAt, String note, UUID actor) {
	}

	/** 요청에 답함 → 요청한 팀 (WAR) */
	public record ChangeAnswered(UUID warId, UUID requesterTeam, WarRequestType type, boolean accepted, UUID actor) {
	}

	/** 노쇼 신고 → 신고당한 팀 (WAR) */
	public record NoShowReported(UUID warId, UUID reporterTeam, UUID actor) {
	}

}
