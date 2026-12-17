package com.lftall.site;

import java.util.Collection;
import java.util.UUID;

/**
 * 서비스 공지에서 생긴 일 (#207). 서비스가 {@code ApplicationEventPublisher} 로 발행하고,
 * 알림은 notification 패키지의 NoticeNotifications 가 같은 트랜잭션 안에서 만듦 (이 패키지는 알림을 모름).
 * actor = 일을 한 사람 (그 사람에게는 알림을 안 보냄, 예약 작업은 null)
 */
public final class NoticeEvents {

	private NoticeEvents() {
	}

	/** 공지 게시 → 받는 사람 (NOTICE). 제목 앞에 [종류], 본문 첫 줄 (80자). 제목 · 본문은 관리자가 쓴 그대로 */
	public record Published(Collection<UUID> to, UUID noticeId, String kind, String title, String body, boolean email, boolean dm, UUID actor) {
	}

}
