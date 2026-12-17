package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.APPLY;
import static com.lftall.notification.NotificationDtos.RESULT;
import static com.lftall.notification.NotificationTexts.INBOX_CTA;
import static com.lftall.notification.NotificationTexts.clan;
import static com.lftall.notification.NotificationTexts.gameLabel;
import static com.lftall.notification.NotificationTexts.inbox;
import static com.lftall.notification.NotificationTexts.join;
import static com.lftall.notification.NotificationTexts.q;
import static com.lftall.notification.NotificationTexts.subject;
import static com.lftall.notification.NotificationTexts.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.common.Labels;
import com.lftall.common.Lang;
import com.lftall.inbox.RequestEvents;
import com.lftall.inbox.RequestKind;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationService.Msg;
import com.lftall.notification.NotifierRepository.RequestCtx;

/**
 * 신청함 알림 (APPLY · RESULT) — RequestEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class RequestNotifications {

	private final NotificationService notifications;
	private final NotifierRepository repo;

	RequestNotifications(NotificationService notifications, NotifierRepository repo) {
		this.notifications = notifications;
		this.repo = repo;
	}

	/** 신청이 들어옴 → 받는 쪽 (APPLY) */
	@EventListener
	void requestReceived(RequestEvents.Received e) {
		UUID requestId = e.requestId();
		UUID actor = e.actor();
		RequestCtx r = repo.request(requestId).orElse(null);
		if (r == null) {
			return;
		}
		var to = new ArrayList<UUID>(repo.clanStaff(r.toClanId()));
		to.add(r.toUserId());
		if (r.kind() == RequestKind.MATCH || r.kind() == RequestKind.MERC) {
			to.add(r.postLeadUserId());
		}
		// DM · 이메일에는 신청자 디스코드를 넣음 (BACKEND.md 5장)
		var extras = new Extras(null, r.fromDiscord() == null ? null : "신청자 디스코드: " + r.fromDiscord(), null, null);
		String from = clan(r.fromClanTag(), r.fromClanName());
		notifications.sendIn(to, actor, APPLY, inbox(r), INBOX_CTA, rd -> {
			Lang l = rd.lang();
			return switch (r.kind()) {
				case MATCH -> l == Lang.EN
						? new Msg(from + " sent a match request to " + q(r.postTitle()),
								join(r.league() == null ? null : Labels.en(r.league()) + " League",
										r.promo() ? "Promotion match" : null, when(r.startsAt(), rd)))
						: new Msg(subject(from) + " 「" + r.postTitle() + "」에 대전 신청을 보냈어요",
								join(r.league() == null ? null : r.league() + " 리그", r.promo() ? "승강전" : null,
										when(r.startsAt(), rd)));
				case MERC -> new Msg(l.pick(r.fromNickname() + " 님이 「" + r.postTitle() + "」에 용병 신청을 보냈어요",
						r.fromNickname() + " applied as a merc for " + q(r.postTitle())),
						join(Labels.of(r.position(), l), Labels.of(r.tier(), l)));
				case OFFER -> new Msg(l.pick(subject(from) + " 용병 제안을 보냈어요", from + " offered you a merc spot"),
						join(l.pick("「" + r.postTitle() + "」", q(r.postTitle())), when(r.startsAt(), rd)));
				default -> new Msg(r.recruitTitle() != null
						? l.pick(r.fromNickname() + " 님이 「" + r.recruitTitle() + "」 모집 글로 가입을 신청했어요",
								r.fromNickname() + " asked to join via " + q(r.recruitTitle()))
						: l.pick(r.fromNickname() + " 님이 " + gameLabel(r.joinGame()) + " 팀 가입을 신청했어요",
								r.fromNickname() + " asked to join your " + Labels.en(gameLabel(r.joinGame()))
										+ " team"),
						join(Labels.of(r.position(), l), Labels.of(r.tier(), l)));
			};
		}, extras);
	}

	/** 받은 쪽이 수락 → 신청자 (RESULT) */
	@EventListener
	void requestAccepted(RequestEvents.Accepted e) {
		UUID requestId = e.requestId();
		UUID actor = e.actor();
		RequestCtx r = repo.request(requestId).orElse(null);
		if (r == null) {
			return;
		}
		String to = clan(r.toClanTag(), r.toClanName());
		notifications.sendIn(List.of(r.fromUserId()), actor, RESULT, inbox(r),
				r.kind() == RequestKind.JOIN ? INBOX_CTA : "디스코드 보기", rd -> {
					Lang l = rd.lang();
					String open = l.pick("상대 디스코드가 공개됐어요", "Their Discord is now visible");
					return switch (r.kind()) {
						case MATCH -> new Msg(l.pick(subject(to) + " 대전 신청을 수락했어요",
								to + " accepted your match request"),
								join(when(r.startsAt(), rd), Labels.of(r.format(), l), open));
						case MERC -> new Msg(l.pick(subject(to) + " 용병 신청을 수락했어요",
								to + " accepted your merc application"), join(when(r.startsAt(), rd), open));
						case OFFER -> new Msg(l.pick(r.authorNickname() + " 님이 용병 제안을 수락했어요",
								r.authorNickname() + " accepted your merc offer"), join(when(r.startsAt(), rd), open));
						default -> new Msg(l.pick(to + " 가입이 승인됐어요", "Your request to join " + to + " was approved"),
								null);
					};
				}, r.kind() == RequestKind.JOIN // 가입 승인 DM 에는 클랜 디스코드 초대 링크 (봇이 1회용으로, 안 되면 저장된 링크)
						? new Extras(null, null, r.toClanServerId(), r.toClanInvite())
						: Extras.NONE);
	}

	/** 거절 · 글 마감 · 기한 만료 등으로 마감 → 신청자 (RESULT). 거절도 신청자에게는 "마감" */
	@EventListener
	void requestsClosed(RequestEvents.Closed e) {
		Collection<UUID> requestIds = e.requestIds();
		UUID actor = e.actor();
		for (RequestCtx r : repo.requests(requestIds)) {
			boolean join = r.kind() == RequestKind.JOIN;
			String clan = clan(r.toClanTag(), r.toClanName());
			notifications.sendIn(List.of(r.fromUserId()), actor, RESULT, inbox(r), INBOX_CTA,
					rd -> new Msg(join
							? rd.lang().pick(clan + " 가입 신청이 마감됐어요", "Your request to join " + clan + " has closed")
							: rd.lang().pick("「" + r.postTitle() + "」 신청이 마감됐어요",
									"Your request for " + q(r.postTitle()) + " has closed"),
							null));
		}
	}

	/** 게시판 글 수정 → 대기 중인 신청자 (RESULT) */
	@EventListener
	void postEdited(RequestEvents.PostEdited e) {
		UUID postId = e.postId();
		UUID actor = e.actor();
		for (RequestCtx r : repo.requests(repo.pendingForPost(postId))) {
			notifications.sendIn(List.of(r.fromUserId()), actor, RESULT, inbox(r), INBOX_CTA,
					rd -> rd.lang() == Lang.EN
							? new Msg(q(r.postTitle()) + " was edited", "Please check the changes to the post you applied to.")
							: new Msg("「" + r.postTitle() + "」 글이 수정됐어요", "신청한 글의 바뀐 내용을 확인해 주세요"));
		}
	}

}
