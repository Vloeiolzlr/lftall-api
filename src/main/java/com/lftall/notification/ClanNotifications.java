package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.APPLY;
import static com.lftall.notification.NotificationTexts.clan;

import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.clan.ClanEvents;
import com.lftall.common.Lang;
import com.lftall.notification.NotificationService.Msg;

/**
 * 클랜 알림 (APPLY) — ClanEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class ClanNotifications {

	private final NotificationService notifications;
	private final NotifierRepository repo;

	ClanNotifications(NotificationService notifications, NotifierRepository repo) {
		this.notifications = notifications;
		this.repo = repo;
	}

	/** 클랜원 탈퇴 → 클랜장 · 운영진 (APPLY, 스위치대로). 탈퇴한 본인은 이미 명단에 없음 */
	@EventListener
	void clanMemberLeft(ClanEvents.MemberLeft e) {
		UUID clanId = e.clanId();
		String tag = e.tag();
		String name = e.name();
		String nickname = e.nickname();
		UUID actor = e.actor();
		boolean anon = nickname == null || nickname.isBlank();
		String who = anon ? "클랜원" : nickname + "님";
		String clan = clan(tag, name);
		notifications.sendIn(repo.clanStaff(clanId), actor, APPLY, "/me/clan", "클랜 관리 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg((anon ? "A member" : nickname) + " left " + clan,
								"They've been removed from every game team roster.")
						: new Msg(who + "이 " + clan + "을 탈퇴했어요", "모든 게임 팀 명단에서 빠졌어요"));
	}

}
