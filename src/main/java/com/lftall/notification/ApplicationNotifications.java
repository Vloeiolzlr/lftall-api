package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.POSTING;
import static com.lftall.notification.NotificationTexts.join;
import static com.lftall.notification.NotificationTexts.q;

import java.util.List;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.application.ApplicationEvents;
import com.lftall.application.ApplicationStatus;
import com.lftall.common.Labels;
import com.lftall.common.Lang;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationService.Msg;
import com.lftall.notification.NotifierRepository.ApplicationCtx;

/**
 * 공고 지원 알림 (POSTING) — ApplicationEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class ApplicationNotifications {

	private final NotificationService notifications;
	private final NotifierRepository repo;

	ApplicationNotifications(NotificationService notifications, NotifierRepository repo) {
		this.notifications = notifications;
		this.repo = repo;
	}

	/** 새 지원자 → 구단 (POSTING). 비회원 지원(#231, 선수 계정 없음)은 닉네임 · 티어 대신 "비회원 지원" */
	@EventListener
	void applicationReceived(ApplicationEvents.Received e) {
		UUID applicationId = e.applicationId();
		UUID actor = e.actor();
		ApplicationCtx a = repo.application(applicationId).orElse(null);
		if (a == null) {
			return;
		}
		notifications.sendIn(List.of(a.orgOwnerUserId()), actor, POSTING,
				"/me/org/postings/" + a.postingId() + "/applicants", "지원자 보기",
				rd -> new Msg(rd.lang().pick("「" + a.postingTitle() + "」에 새 지원자가 있어요",
						"New applicant for " + q(a.postingTitle())),
						a.playerUserId() == null
								? join(rd.lang().pick("비회원 지원", "Guest application"), Labels.of(a.position(), rd.lang()))
								: join(a.nickname(), Labels.of(a.position(), rd.lang()), Labels.of(a.tier(), rd.lang()))),
				new Extras(a.contactEmail(), null, null, null)); // 이메일은 공고 연락 이메일로 (없으면 로그인 이메일)
	}

	/**
	 * 7일 넘게 검토 중인 지원 → 구단 (POSTING, #181). 공고마다 한 번에 묶어서, 지원마다 한 번만 (ApplicationReminderJob).
	 * 주소는 새 지원자 알림과 같음 → 구단이 지원자 화면을 열면 함께 읽음
	 */
	@EventListener
	void applicationsWaiting(ApplicationEvents.Waiting e) {
		UUID postingId = e.postingId();
		int count = e.count();
		var p = repo.postingOwner(postingId).orElse(null);
		if (p == null || p.ownerUserId() == null) {
			return;
		}
		notifications.sendIn(List.of(p.ownerUserId()), null, POSTING,
				"/me/org/postings/" + postingId + "/applicants", "지원자 보기",
				rd -> new Msg(rd.lang().pick("「" + p.title() + "」에 일주일 넘게 검토하지 않은 지원이 " + count + "건 있어요",
						count + (count == 1 ? " application" : " applications") + " waiting over a week for "
								+ q(p.title())),
						rd.lang().pick("지원자가 결과를 기다리고 있어요. 확인 후 상태를 바꿔 주세요.",
								"Applicants are waiting. Please review and update their status.")),
				new Extras(p.contactEmail(), null, null, null)); // 이메일은 공고 연락 이메일로 (없으면 로그인 이메일)
	}

	/** 합격 · 불합격 (선수에게는 "마감") → 선수 (POSTING). changed = 앞서 보낸 결과가 뒤집힘 */
	@EventListener
	void applicationResult(ApplicationEvents.Decided e) {
		UUID applicationId = e.applicationId();
		ApplicationStatus status = e.status();
		boolean changed = e.changed();
		UUID actor = e.actor();
		ApplicationCtx a = repo.application(applicationId).orElse(null);
		if (a == null || a.playerUserId() == null) { // 비회원 지원은 알림 받을 계정이 없음 (#231)
			return;
		}
		boolean pass = status == ApplicationStatus.PASS;
		String t = a.postingTitle();
		notifications.sendIn(List.of(a.playerUserId()), actor, POSTING, "/postings/" + a.postingId(), "공고 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg(changed ? "The result for " + q(t) + " has changed · " + (pass ? "Passed" : "Closed")
								: pass ? "Your result for " + q(t) + " is in · Passed"
										: "Recruiting for " + q(t) + " has closed",
								pass ? join(a.orgName(), "The team will contact you about next steps.") : a.orgName())
						: new Msg(changed ? "지원하신 「" + t + "」 결과가 바뀌었어요 · " + (pass ? "합격" : "마감")
								: pass ? "지원하신 「" + t + "」 결과가 나왔어요 · 합격" : "지원하신 「" + t + "」 모집이 마감됐어요",
								pass ? join(a.orgName(), "이후 일정은 구단이 연락드려요") : a.orgName()));
	}

}
