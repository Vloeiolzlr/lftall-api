package com.lftall.inbox;

import java.util.Collection;
import java.util.UUID;

/**
 * 신청함(대전 · 용병 · 제안 · 가입 신청)에서 생긴 일 (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 RequestNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class RequestEvents {

	private RequestEvents() {
	}

	/** 신청이 들어옴 → 받는 쪽 (APPLY) */
	public record Received(UUID requestId, UUID actor) {
	}

	/** 받은 쪽이 수락 → 신청자 (RESULT) */
	public record Accepted(UUID requestId, UUID actor) {
	}

	/** 거절 · 글 마감 · 기한 만료 등으로 마감 → 신청자 (RESULT). 거절도 신청자에게는 "마감" */
	public record Closed(Collection<UUID> requestIds, UUID actor) {
	}

	/** 게시판 글 수정 → 대기 중인 신청자 (RESULT) */
	public record PostEdited(UUID postId, UUID actor) {
	}

}
