package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.NOTICE;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.common.Labels;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationService.Msg;
import com.lftall.site.NoticeEvents;

/**
 * 서비스 공지 알림 (NOTICE) — NoticeEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class NoticeNotifications {

	private final NotificationService notifications;

	NoticeNotifications(NotificationService notifications) {
		this.notifications = notifications;
	}

	/** 공지 게시 → 받는 사람 (NOTICE). 제목 앞에 [종류], 본문 첫 줄 (80자). 제목 · 본문은 관리자가 쓴 그대로 */
	@EventListener
	void noticePublished(NoticeEvents.Published e) {
		Collection<UUID> to = e.to();
		UUID noticeId = e.noticeId();
		String kind = e.kind();
		String title = e.title();
		String body = e.body();
		boolean email = e.email();
		boolean dm = e.dm();
		UUID actor = e.actor();
		String first = body == null ? "" : body.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst()
				.orElse("");
		String preview = first.length() > 80 ? first.substring(0, 80) + "…" : first;
		String kindKo = NOTICE_KINDS.getOrDefault(kind, "공지");
		notifications.sendIn(to, actor, NOTICE, "/notices/" + noticeId, "공지 보기",
				rd -> new Msg("[" + Labels.of(kindKo, rd.lang()) + "] " + title, preview.isEmpty() ? null : preview),
				Extras.only(email, dm));
	}

	private static final Map<String, String> NOTICE_KINDS = Map.of("MAINT", "점검", "UPDATE", "업데이트", "POLICY",
			"정책 변경", "EVENT", "이벤트");


}
