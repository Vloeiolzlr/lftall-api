package com.lftall.clan;

import java.util.UUID;

/**
 * 클랜에서 생긴 일 (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 ClanNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class ClanEvents {

	private ClanEvents() {
	}

	/** 클랜원 탈퇴 → 클랜장 · 운영진 (APPLY, 스위치대로). 탈퇴한 본인은 이미 명단에 없음 */
	public record MemberLeft(UUID clanId, String tag, String name, String nickname, UUID actor) {
	}

}
