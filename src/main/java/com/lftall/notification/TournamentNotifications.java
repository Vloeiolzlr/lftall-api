package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.NOTICE;
import static com.lftall.notification.NotificationTexts.owner;
import static com.lftall.notification.NotificationTexts.q;

import java.util.Collection;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.common.Lang;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationService.Msg;
import com.lftall.tournament.TournamentEvents;

/**
 * 대회 게시판 알림 (NOTICE) — TournamentEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class TournamentNotifications {

	private final NotificationService notifications;

	TournamentNotifications(NotificationService notifications) {
		this.notifications = notifications;
	}

	/** 승인 → 등록자 (NOTICE, 회원 스위치대로) */
	@EventListener
	void tournamentApproved(TournamentEvents.Approved e) {
		UUID userId = e.userId();
		UUID id = e.id();
		String title = e.title();
		UUID actor = e.actor();
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + id, "대회 보기", rd -> rd.lang() == Lang.EN
				? new Msg("Your tournament post " + q(title) + " was approved", "It now shows on the tournament board.")
				: new Msg("「" + title + "」 대회 글이 승인됐어요", "지금부터 대회 게시판에 보여요."));
	}

	/** 반려 → 등록자 (사유 포함, 스위치 무시 사이트 + DM + 이메일). 고쳐서 다시 내면 다시 검토 */
	@EventListener
	void tournamentRejected(TournamentEvents.Rejected e) {
		UUID userId = e.userId();
		UUID id = e.id();
		String title = e.title();
		String reason = e.reason();
		UUID actor = e.actor();
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + id, "글 고치기", rd -> rd.lang() == Lang.EN
				? new Msg("Your tournament post " + q(title) + " was declined",
						"Reason: " + reason + " · Edit and resubmit it and our team will check again.")
				: new Msg("「" + title + "」 대회 글이 반려됐어요", "사유: " + reason + " · 고쳐서 다시 올리면 운영팀이 다시 확인해요."),
				Extras.ALWAYS);
	}

	/** 관리자 숨김 · 해제 → 등록자 (숨김은 스위치 무시) */
	@EventListener
	void tournamentHidden(TournamentEvents.Hidden e) {
		UUID userId = e.userId();
		UUID id = e.id();
		String title = e.title();
		boolean hidden = e.hidden();
		String reason = e.reason();
		UUID actor = e.actor();
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + id, "대회 보기", rd -> rd.lang() == Lang.EN
				? hidden ? new Msg("Your tournament post " + q(title) + " was hidden", "Reason: " + reason)
						: new Msg("Your tournament post " + q(title) + " is public again",
								"It shows on the tournament board again.")
				: hidden ? new Msg("「" + title + "」 대회 글이 비공개 처리됐어요", "사유: " + reason)
						: new Msg("「" + title + "」 대회 글이 다시 공개됐어요", "지금부터 다시 대회 게시판에 보여요."),
				hidden ? Extras.ALWAYS : Extras.NONE);
	}

	/** 관리자 삭제 → 등록자 (글이 없어서 대회 게시판으로) */
	@EventListener
	void tournamentDeleted(TournamentEvents.Deleted e) {
		UUID userId = e.userId();
		String title = e.title();
		String reason = e.reason();
		UUID actor = e.actor();
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments", "대회 게시판 보기", rd -> rd.lang() == Lang.EN
				? new Msg("Your tournament post " + q(title) + " was deleted", "Reason: " + reason)
				: new Msg("「" + title + "」 대회 글이 삭제됐어요", "사유: " + reason), Extras.ALWAYS);
	}

	/** 제보로 대회 글을 씀 → 제보한 회원 (#150) */
	@EventListener
	void tournamentTipUsed(TournamentEvents.TipUsed e) {
		UUID userId = e.userId();
		UUID tournamentId = e.tournamentId();
		String title = e.title();
		UUID actor = e.actor();
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + tournamentId, "대회 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg("The tournament you shared is now posted", q(title) + " · Thanks for letting us know.")
						: new Msg("공유해 주신 대회가 올라갔어요", "「" + title + "」 · 알려 주셔서 고마워요."));
	}

	/** 제보를 닫음 (중복 · 가짜 등) → 제보한 회원 (#150) */
	@EventListener
	void tournamentTipClosed(TournamentEvents.TipClosed e) {
		UUID userId = e.userId();
		String reason = e.reason();
		UUID actor = e.actor();
		notifications.sendIn(owner(userId), actor, NOTICE, "/me/tournaments", "공유한 대회 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg("We decided not to post the tournament you shared", "Reason: " + reason)
						: new Msg("공유해 주신 대회는 올리지 않기로 했어요", "사유: " + reason));
	}

	/**
	 * 관리자 확인이 필요한 대회 글 → 활성 관리자 전원 (2026-12-02 결정: 사이드바 배지 + 디스코드 DM).
	 * 스위치 무시하고 DM 만 (이메일 없음), 디스코드를 연결한 관리자에게만 감. 관리자 알림은 한국어만 (L-4)
	 */
	@EventListener
	void tournamentNeedsReview(TournamentEvents.NeedsReview e) {
		Collection<UUID> adminUserIds = e.adminUserIds();
		String title = e.title();
		String what = e.what();
		UUID actor = e.actor();
		notifications.send(adminUserIds, actor, NOTICE, "/admin/tournaments", "확인하기",
				z -> new Msg(what + " · 「" + title + "」", "원문 링크를 열어 확인해 주세요."),
				new Extras(null, null, null, null, true, false, true));
	}

}
