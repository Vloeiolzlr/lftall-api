package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.NOTICE;
import static com.lftall.notification.NotificationDtos.REPORT;
import static com.lftall.notification.NotificationTexts.clan;
import static com.lftall.notification.NotificationTexts.owner;
import static com.lftall.notification.NotificationTexts.q;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.admin.AdminEvents;
import com.lftall.auth.User.Role;
import com.lftall.common.Labels;
import com.lftall.common.Lang;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationService.Msg;

/**
 * 관리자 처리 알림 (NOTICE · REPORT) — AdminEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class AdminNotifications {

	private final NotificationService notifications;

	AdminNotifications(NotificationService notifications) {
		this.notifications = notifications;
	}

	/** 구단 인증 승인 · 반려 → 구단 담당자 (NOTICE). 반려 본문 = 관리자가 보낸 안내문 그대로 */
	@EventListener
	void orgVerificationDecided(AdminEvents.OrgVerificationDecided e) {
		UUID orgOwnerUserId = e.orgOwnerUserId();
		boolean approved = e.approved();
		String message = e.message();
		UUID actor = e.actor();
		notifications.sendIn(List.of(orgOwnerUserId), actor, NOTICE, "/me/org", "구단 정보 보기", rd -> {
			Lang l = rd.lang();
			return approved
					? new Msg(l.pick("구단 인증이 승인됐어요", "Your team verification was approved"),
							l.pick("구단 프로필에 인증 배지가 붙었어요", "Your team profile now shows the verified badge."))
					: new Msg(l.pick("구단 인증이 반려됐어요", "Your team verification was declined"), message);
		});
	}

	/**
	 * 클랜 심사 승인 · 반려 → 클랜장 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #39).
	 * addTeam = 게임 팀 추가 신청, 반려 본문 = 관리자가 보낸 안내문 그대로
	 */
	@EventListener
	void clanReviewDecided(AdminEvents.ClanReviewDecided e) {
		UUID leaderUserId = e.leaderUserId();
		UUID clanId = e.clanId();
		String tag = e.tag();
		String name = e.name();
		boolean addTeam = e.addTeam();
		boolean approved = e.approved();
		String message = e.message();
		UUID actor = e.actor();
		String clan = clan(tag, name);
		String what = addTeam ? "게임 팀 추가 신청" : "클랜 신청";
		String whatEn = addTeam ? "request to add a game team" : "clan application";
		notifications.sendIn(List.of(leaderUserId), actor, NOTICE, "/clans/" + clanId, "클랜 보기",
				rd -> rd.lang() == Lang.EN
						? approved
								? new Msg("Your " + whatEn + " for " + clan + " was approved",
										addTeam ? "The new game team starts in placement (rating 1,000)."
												: "You're now a verified clan, starting at rating 1,000 · placement.")
								: new Msg("Your " + whatEn + " for " + clan + " was declined", message)
						: approved
								? new Msg(clan + " " + what + "이 승인됐어요",
										addTeam ? "새 게임 팀이 배치 중(레이팅 1,000)으로 시작해요"
												: "인증 클랜이 됐어요. 레이팅 1,000 · 배치 중으로 시작해요")
								: new Msg(clan + " " + what + "이 반려됐어요", message),
				Extras.ALWAYS);
	}

	/**
	 * 신고 처리(숨김 · 경고 · 정지) → 대상 주인 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #41).
	 * 본문 = 관리자가 보낸 안내문 그대로, 숨긴 대상도 주인은 볼 수 있어서 대상 페이지로
	 */
	@EventListener
	void reportOwnerNotified(AdminEvents.ReportActionTaken e) {
		UUID ownerUserId = e.ownerUserId();
		String href = e.href();
		String label = e.label();
		String message = e.message();
		UUID actor = e.actor();
		notifications.sendIn(owner(ownerUserId), actor, NOTICE, href, "내용 보기",
				rd -> new Msg(rd.lang().pick("「" + label + "」 신고 검토 결과를 알려드려요",
						"Report review result for " + q(Labels.en(label))), message),
				Extras.ALWAYS);
	}

	/** 처리 · 기각 → 그 묶음의 신고자 모두 (REPORT). 어떤 제재인지는 안 알림, 숨긴 대상은 404 라서 알림 목록으로 */
	@EventListener
	void reportDecided(AdminEvents.ReportDecided e) {
		Collection<UUID> reporters = e.reporters();
		String label = e.label();
		boolean resolved = e.resolved();
		UUID actor = e.actor();
		notifications.sendIn(reporters, actor, REPORT, "/notifications", "알림 보기", rd -> rd.lang() == Lang.EN
				? new Msg(resolved ? "We reviewed " + q(Labels.en(label)) + " you reported and took action"
						: "We reviewed " + q(Labels.en(label)) + " you reported, but it didn't break our policy",
						"Thank you for letting us know.")
				: resolved ? new Msg("신고하신 「" + label + "」을 검토해 조치했어요", "알려 주셔서 감사합니다")
						: new Msg("신고하신 「" + label + "」을 검토했지만 운영정책 위반이 아니었어요", "알려 주셔서 감사합니다"));
	}

	/** 경고 · 정지 → 회원. 관리자가 쓴 안내문 그대로. days = null 이면 경고, "PERM" 이면 영구 */
	@EventListener
	void memberSanctioned(AdminEvents.MemberSanctioned e) {
		UUID userId = e.userId();
		String days = e.days();
		String message = e.message();
		UUID actor = e.actor();
		notifications.sendIn(List.of(userId), actor, NOTICE, "/notifications", "알림 보기", rd -> new Msg(
				rd.lang() == Lang.EN
						? days == null ? "A warning was recorded for a policy violation"
								: "PERM".equals(days) ? "Your account has been permanently restricted"
										: "Your account has been restricted for " + days + " days"
						: days == null ? "운영정책 위반으로 경고가 기록되었어요"
								: "PERM".equals(days) ? "계정 이용이 영구 제한되었어요" : "계정 이용이 " + days + "일간 제한되었어요",
				message), Extras.ALWAYS);
	}

	/** 경고가 쌓여 자동 정지 → 회원 */
	@EventListener
	void memberAutoSuspended(AdminEvents.MemberAutoSuspended e) {
		UUID userId = e.userId();
		int warns = e.warns();
		String days = e.days();
		notifications.sendIn(List.of(userId), null, NOTICE, "/notifications", "알림 보기", rd -> rd.lang() == Lang.EN
				? new Msg(warns + " warnings have restricted your account for " + days + " days",
						"You can use it again automatically when the period ends. If you disagree, please contact our team.")
				: new Msg("경고 " + warns + "회가 쌓여 계정 이용이 " + days + "일간 제한되었어요",
						"기간이 끝나면 자동으로 다시 이용할 수 있어요. 이의가 있으시면 운영팀 문의로 연락해 주세요."),
				Extras.ALWAYS);
	}

	/** 운영팀이 프로필을 고침 → 회원 (#100). 사유 그대로, 디스코드 · 이메일은 회원 알림 설정대로 */
	@EventListener
	void memberProfileEdited(AdminEvents.MemberProfileEdited e) {
		UUID userId = e.userId();
		boolean org = e.org();
		String reason = e.reason();
		UUID actor = e.actor();
		notifications.sendIn(List.of(userId), actor, NOTICE, org ? "/me/org/edit" : "/me/profile", "프로필 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg(org ? "Our team edited your team info" : "Our team edited your profile", "Reason: " + reason)
						: new Msg(org ? "운영팀이 구단 정보를 수정했어요" : "운영팀이 프로필을 수정했어요", "사유: " + reason));
	}

	/** 정지 해제 (관리자 · 기간 만료) → 회원. actor = null 이면 자동 */
	@EventListener
	void memberReleased(AdminEvents.MemberReleased e) {
		UUID userId = e.userId();
		UUID actor = e.actor();
		notifications.sendIn(List.of(userId), actor, NOTICE, "/", "LFTALL 열기", rd -> rd.lang() == Lang.EN
				? new Msg("Your account restriction has been lifted", "You can use LFTALL again from now on.")
				: new Msg("계정 이용 제한이 풀렸어요", "지금부터 LFTALL 을 다시 이용할 수 있어요."), Extras.ALWAYS);
	}

	/** 운영팀 탈퇴 처리 → 회원 (로그인은 못 하니 사실상 DM · 이메일) */
	@EventListener
	void memberWithdrawn(AdminEvents.MemberWithdrawn e) {
		UUID userId = e.userId();
		UUID actor = e.actor();
		notifications.sendIn(List.of(userId), actor, NOTICE, "/", "LFTALL 열기", rd -> rd.lang() == Lang.EN
				? new Msg("Our team has closed your account",
						"Your personal data will be deleted in 30 days. If you disagree, please contact our team.")
				: new Msg("운영팀에서 탈퇴 처리했어요", "30일 뒤 개인정보가 삭제됩니다. 이의가 있으시면 운영팀 문의로 연락해 주세요."),
				Extras.ALWAYS);
	}

	/** 운영팀이 역할을 바꿈 → 회원 (#144). 세션이 끊겨서 DM · 이메일로도 (스위치 무시), 다시 로그인하면 새 역할 첫 화면 */
	@EventListener
	void memberRoleChanged(AdminEvents.MemberRoleChanged e) {
		UUID userId = e.userId();
		String label = e.label();
		Role role = e.role();
		String reason = e.reason();
		UUID actor = e.actor();
		String href = switch (role) {
			case PLAYER -> "/me/profile";
			case ORG -> "/me/org/edit";
			default -> "/";
		};
		String en = switch (role) {
			case PLAYER -> "Player";
			case ORG -> "Team";
			case HOST -> "Host";
			default -> label;
		};
		notifications.sendIn(List.of(userId), actor, NOTICE, href, "LFTALL 열기", rd -> rd.lang() == Lang.EN
				? new Msg("Your account type changed to " + en,
						"Log in again to use the " + en + " menu. Reason: " + reason)
				: new Msg("회원 종류가 " + label + (role == Role.ORG ? "으로" : "로") + " 바뀌었어요",
						"다시 로그인하면 " + label + " 메뉴로 이용할 수 있어요. 사유: " + reason),
				Extras.ALWAYS);
	}

	/**
	 * 관리자 숨김 · 강제 마감 → 구단 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #47).
	 * 본문 = 관리자가 보낸 안내문 그대로, 숨긴 공고도 구단은 볼 수 있어서 공고 페이지로
	 */
	@EventListener
	void postingModerated(AdminEvents.PostingModerated e) {
		UUID orgOwnerUserId = e.orgOwnerUserId();
		UUID postingId = e.postingId();
		String title = e.title();
		boolean hidden = e.hidden();
		String message = e.message();
		UUID actor = e.actor();
		notifications.sendIn(owner(orgOwnerUserId), actor, NOTICE, "/postings/" + postingId, "공고 보기",
				rd -> new Msg(rd.lang() == Lang.EN
						? "Your posting " + q(title) + " was " + (hidden ? "hidden" : "closed") + " by our team"
						: "「" + title + "」 공고가 " + (hidden ? "비공개" : "마감") + " 처리됐어요", message),
				Extras.ALWAYS);
	}

	/** 숨김 해제 → 구단 */
	@EventListener
	void postingUnhidden(AdminEvents.PostingUnhidden e) {
		UUID orgOwnerUserId = e.orgOwnerUserId();
		UUID postingId = e.postingId();
		String title = e.title();
		UUID actor = e.actor();
		notifications.sendIn(owner(orgOwnerUserId), actor, NOTICE, "/postings/" + postingId, "공고 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg("Your posting " + q(title) + " is public again", "It shows in the job list again.")
						: new Msg("「" + title + "」 공고가 다시 공개됐어요", "지금부터 다시 공고 목록에 보여요."),
				Extras.ALWAYS);
	}

	/** 삭제 → 구단 (공고가 없어서 구단 관리로). 지원자에게는 안 보냄 */
	@EventListener
	void postingDeleted(AdminEvents.PostingDeleted e) {
		UUID orgOwnerUserId = e.orgOwnerUserId();
		String title = e.title();
		UUID actor = e.actor();
		notifications.sendIn(owner(orgOwnerUserId), actor, NOTICE, "/me/org", "구단 관리 보기", rd -> rd.lang() == Lang.EN
				? new Msg("Your posting " + q(title) + " was deleted",
						"Under our policy, the posting and its applications were deleted. Please contact our team with any questions.")
				: new Msg("「" + title + "」 공고가 삭제됐어요",
						"운영정책에 따라 공고와 받은 지원이 삭제됐어요. 궁금한 점은 운영팀 문의로 연락해 주세요."),
				Extras.ALWAYS);
	}

	/** 관리자 구단 숨김 · 다시 보이기 → 구단 주인 (#193). 숨김은 스위치 무시 (사이트 + DM + 이메일) */
	@EventListener
	void orgHidden(AdminEvents.OrgHidden e) {
		UUID ownerUserId = e.ownerUserId();
		boolean hidden = e.hidden();
		String reason = e.reason();
		UUID actor = e.actor();
		notifications.sendIn(owner(ownerUserId), actor, NOTICE, "/me/org", "구단 관리", rd -> rd.lang() == Lang.EN
				? hidden ? new Msg("Your organization was hidden by our team",
						"Reason: " + reason + " · Your organization and its postings are hidden from others. Fix it and contact us.")
						: new Msg("Your organization is public again", "Your organization and its postings show again.")
				: hidden ? new Msg("구단이 비공개 처리됐어요",
						"사유: " + reason + " · 구단과 공고가 다른 사람에게 안 보여요. 고친 뒤 문의해 주세요.")
						: new Msg("구단이 다시 공개됐어요", "구단과 공고가 다시 보여요."),
				hidden ? Extras.ALWAYS : Extras.NONE);
	}

}
