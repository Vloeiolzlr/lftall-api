package com.lftall.application;

import java.util.UUID;

/**
 * 공고 지원에서 생긴 일 (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 ApplicationNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class ApplicationEvents {

	private ApplicationEvents() {
	}

	/** 새 지원자 → 구단 (POSTING) */
	public record Received(UUID applicationId, UUID actor) {
	}

	/**
	 * 7일 넘게 검토 중인 지원 → 구단 (POSTING, #181). 공고마다 한 번에 묶어서, 지원마다 한 번만 (ApplicationReminderJob).
	 * 주소는 새 지원자 알림과 같음 → 구단이 지원자 화면을 열면 함께 읽음
	 */
	public record Waiting(UUID postingId, int count) {
	}

	/** 합격 · 불합격 (선수에게는 "마감") → 선수 (POSTING). changed = 앞서 보낸 결과가 뒤집힘 */
	public record Decided(UUID applicationId, ApplicationStatus status, boolean changed, UUID actor) {
	}

}
