package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.APPLY;
import static com.lftall.notification.NotificationDtos.NOTICE;
import static com.lftall.notification.NotificationDtos.POSTING;
import static com.lftall.notification.NotificationDtos.REPORT;
import static com.lftall.notification.NotificationDtos.RESULT;
import static com.lftall.notification.NotificationDtos.WAR;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;
import com.lftall.common.Labels;
import com.lftall.common.Lang;
import com.lftall.notification.DeliveryService.Extras;
import com.lftall.notification.NotificationService.Msg;
import com.lftall.notification.NotificationService.Reader;
import com.lftall.notification.NotifierRepository.ApplicationCtx;
import com.lftall.notification.NotifierRepository.RequestCtx;
import com.lftall.notification.NotifierRepository.WarCtx;
import com.lftall.notification.NotifierRepository.WarTeam;

/**
 * 일이 생기면 사이트 알림 한 건씩 (2026-10-12 결정, #33). 문구는 서버가 만들고 5-2 의 DM 도 같은 문구를 씀.
 * 경기 시각은 받는 사람 시간대 + 표기 (예: 10.11(토) 20:00 KST). actor = 일을 한 사람 (그 사람에게는 안 보냄, 예약 작업은 null)
 * - 신청함: 받은 신청 → 받는 쪽 (글쓴이 / 클랜장 · 운영진 / 상대 구함 · 용병 구함 글 팀장), 수락 · 마감 · 글 수정 → 신청자
 * - 클랜대전: 확정 · 결과 먼저 입력 · 결과 확정 · 분쟁 · 일정 변경 / 취소 요청과 답 · 노쇼 신고 → 팀을 다루는 사람
 * - 지원: 새 지원자 → 구단, 합격 · 마감 · 결과 변경 → 선수
 * - 관리자 (6-1): 구단 인증 승인 · 반려 → 구단 (NOTICE). (6-2): 클랜 심사 승인 · 반려 → 클랜장 (NOTICE, 스위치 무시 DM + 이메일)
 *   (6-3): 신고 처리 → 대상 주인 (NOTICE, 스위치 무시 DM + 이메일) · 처리 / 기각 → 신고자 (REPORT)
 *   (6-4): 분쟁 판정 → 양쪽 팀 (WAR, 스위치대로)
 *   (6-5): 경고 · 정지 · 정지 해제 · 탈퇴 → 그 회원 (NOTICE, 스위치 무시 DM + 이메일, 정지 · 탈퇴 대기여도 보냄)
 *   (6-7): 서비스 공지 게시 → 대상 회원 (NOTICE, 사이트는 모두 · 이메일 / DM 은 공지에서 켠 채널만 스위치대로)
 * DM · 이메일 (5-2): 받은 신청엔 신청자 디스코드, 가입 승인엔 클랜 초대 링크, 새 지원자 이메일은 공고 연락 이메일로
 */
@Component
public class Notifier {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM.dd");
	private static final DateTimeFormatter DAY_EN = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH);
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
	/** KST · PDT 처럼 서머타임까지 반영한 약자 (약자가 없는 곳은 UTC+08:00) */
	private static final DateTimeFormatter ZONE = DateTimeFormatter.ofPattern("zzz", Locale.ENGLISH);
	private static final String INBOX_CTA = "신청함에서 보기";
	private static final String WAR_HREF = "/clans/war";

	private final NotificationService notifications;
	private final NotifierRepository repo;

	public Notifier(NotificationService notifications, NotifierRepository repo) {
		this.notifications = notifications;
		this.repo = repo;
	}

	// ─────────── 신청함 ───────────

	/** 신청이 들어옴 → 받는 쪽 (APPLY) */
	public void requestReceived(UUID requestId, UUID actor) {
		RequestCtx r = repo.request(requestId).orElse(null);
		if (r == null) {
			return;
		}
		var to = new ArrayList<UUID>(repo.clanStaff(r.toClanId()));
		to.add(r.toUserId());
		if ("MATCH".equals(r.kind()) || "MERC".equals(r.kind())) {
			to.add(r.postLeadUserId());
		}
		// DM · 이메일에는 신청자 디스코드를 넣음 (BACKEND.md 5장)
		var extras = new Extras(null, r.fromDiscord() == null ? null : "신청자 디스코드: " + r.fromDiscord(), null, null);
		String from = clan(r.fromClanTag(), r.fromClanName());
		notifications.sendIn(to, actor, APPLY, inbox(r), INBOX_CTA, rd -> {
			Lang l = rd.lang();
			return switch (r.kind()) {
				case "MATCH" -> l == Lang.EN
						? new Msg(from + " sent a match request to " + q(r.postTitle()),
								join(r.league() == null ? null : Labels.en(r.league()) + " League",
										r.promo() ? "Promotion match" : null, when(r.startsAt(), rd)))
						: new Msg(subject(from) + " 「" + r.postTitle() + "」에 대전 신청을 보냈어요",
								join(r.league() == null ? null : r.league() + " 리그", r.promo() ? "승강전" : null,
										when(r.startsAt(), rd)));
				case "MERC" -> new Msg(l.pick(r.fromNickname() + " 님이 「" + r.postTitle() + "」에 용병 신청을 보냈어요",
						r.fromNickname() + " applied as a merc for " + q(r.postTitle())),
						join(Labels.of(r.position(), l), Labels.of(r.tier(), l)));
				case "OFFER" -> new Msg(l.pick(subject(from) + " 용병 제안을 보냈어요", from + " offered you a merc spot"),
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
	public void requestAccepted(UUID requestId, UUID actor) {
		RequestCtx r = repo.request(requestId).orElse(null);
		if (r == null) {
			return;
		}
		String to = clan(r.toClanTag(), r.toClanName());
		notifications.sendIn(List.of(r.fromUserId()), actor, RESULT, inbox(r),
				"JOIN".equals(r.kind()) ? INBOX_CTA : "디스코드 보기", rd -> {
					Lang l = rd.lang();
					String open = l.pick("상대 디스코드가 공개됐어요", "Their Discord is now visible");
					return switch (r.kind()) {
						case "MATCH" -> new Msg(l.pick(subject(to) + " 대전 신청을 수락했어요",
								to + " accepted your match request"),
								join(when(r.startsAt(), rd), Labels.of(r.format(), l), open));
						case "MERC" -> new Msg(l.pick(subject(to) + " 용병 신청을 수락했어요",
								to + " accepted your merc application"), join(when(r.startsAt(), rd), open));
						case "OFFER" -> new Msg(l.pick(r.authorNickname() + " 님이 용병 제안을 수락했어요",
								r.authorNickname() + " accepted your merc offer"), join(when(r.startsAt(), rd), open));
						default -> new Msg(l.pick(to + " 가입이 승인됐어요", "Your request to join " + to + " was approved"),
								null);
					};
				}, "JOIN".equals(r.kind()) // 가입 승인 DM 에는 클랜 디스코드 초대 링크 (봇이 1회용으로, 안 되면 저장된 링크)
						? new Extras(null, null, r.toClanServerId(), r.toClanInvite())
						: Extras.NONE);
	}

	/** 거절 · 글 마감 · 기한 만료 등으로 마감 → 신청자 (RESULT). 거절도 신청자에게는 "마감" */
	public void requestsClosed(Collection<UUID> requestIds, UUID actor) {
		for (RequestCtx r : repo.requests(requestIds)) {
			boolean join = "JOIN".equals(r.kind());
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
	public void postEdited(UUID postId, UUID actor) {
		for (RequestCtx r : repo.requests(repo.pendingForPost(postId))) {
			notifications.sendIn(List.of(r.fromUserId()), actor, RESULT, inbox(r), INBOX_CTA,
					rd -> rd.lang() == Lang.EN
							? new Msg(q(r.postTitle()) + " was edited", "Please check the changes to the post you applied to.")
							: new Msg("「" + r.postTitle() + "」 글이 수정됐어요", "신청한 글의 바뀐 내용을 확인해 주세요"));
		}
	}

	// ─────────── 클랜대전 ───────────

	/** 경기가 잡힘 → 양쪽 (WAR) */
	public void warScheduled(UUID warId, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		for (WarTeam t : List.of(w.a(), w.b())) {
			String opp = clan(w.other(t.id()));
			war(t, actor, "명단 정하기", rd -> rd.lang() == Lang.EN
					? new Msg("Clan war vs " + opp + " is confirmed",
							join(when(w.startsAt(), rd), Labels.en(w.format()), "Set your lineup before the match starts."))
					: new Msg(with(opp) + " 클랜대전이 확정됐어요",
							join(when(w.startsAt(), rd), w.format(), "출전 명단은 경기 시작 전까지 정해요")));
		}
	}

	/** 한쪽이 결과를 먼저 넣음 → 상대 (WAR) */
	public void warReported(UUID warId, UUID reporterTeam, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		WarTeam r = w.team(reporterTeam);
		String theirs = r.report();
		war(w.other(reporterTeam), actor, "결과 확인", rd -> rd.lang() == Lang.EN
				? new Msg(clan(r) + " entered the result first · please confirm",
						"Their entry " + theirs + " — " + flip(theirs) + " for your side")
				: new Msg(subject(clan(r)) + " 결과를 먼저 입력했어요 · 확인해 주세요",
						"상대 입력 " + theirs + " — 우리 기준 " + flip(theirs)));
	}

	/** 결과 확정 (양쪽 일치 · 48시간 자동 · 노쇼 몰수) → 양쪽 (WAR) */
	public void warConfirmed(UUID warId, UUID actor, boolean forfeit) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null || w.finalScore() == null) {
			return;
		}
		for (WarTeam t : List.of(w.a(), w.b())) {
			String ours = t == w.a() ? w.finalScore() : flip(w.finalScore());
			String opp = clan(w.other(t.id()));
			war(t, actor, "결과 보기", rd -> rd.lang() == Lang.EN
					? new Msg("Clan war result vs " + opp + " is final",
							join(forfeit ? "No-show forfeit" : null, score(ours, rd.lang()), delta(t, rd.lang())))
					: new Msg(with(opp) + " 클랜대전 결과가 확정됐어요",
							join(forfeit ? "노쇼 몰수" : null, score(ours, rd.lang()), delta(t, rd.lang()))));
		}
	}

	/** 두 팀 결과가 다름 → 양쪽 (WAR) */
	public void warDisputed(UUID warId, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		for (WarTeam t : List.of(w.a(), w.b())) {
			String opp = clan(w.other(t.id()));
			war(t, actor, "결과 보기", rd -> rd.lang() == Lang.EN
					? new Msg("Results entered for the match vs " + opp + " don't match",
							"Our team will review the screenshots and decide.")
					: new Msg(with(opp) + " 입력한 결과가 서로 달라요", "운영팀이 스크린샷을 보고 판정해요"));
		}
	}

	/**
	 * 운영팀 분쟁 판정 (6-4) → 양쪽 (WAR). 판정 사유는 두 팀 모두에게 보임 (관리자가 쓴 글 그대로).
	 * voided = 무효 (경기 취소), noShow = 노쇼 분쟁 (무효면 "신고 기각", 승패면 몰수)
	 */
	public void warJudged(UUID warId, boolean voided, boolean noShow, String reason, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null || (!voided && w.finalScore() == null)) {
			return;
		}
		for (WarTeam t : List.of(w.a(), w.b())) {
			String opp = clan(w.other(t.id()));
			if (voided) {
				war(t, actor, "클랜대전 보기", rd -> new Msg(rd.lang() == Lang.EN
						? noShow ? "The no-show report for the match vs " + opp + " was dismissed"
								: "Our team voided the clan war vs " + opp
						: with(opp) + (noShow ? " 경기의 노쇼 신고가 기각됐어요" : " 클랜대전을 운영팀이 무효로 판정했어요"), reason));
				continue;
			}
			String ours = t == w.a() ? w.finalScore() : flip(w.finalScore());
			war(t, actor, "결과 보기", rd -> new Msg(rd.lang().pick(with(opp) + " 클랜대전을 운영팀이 판정했어요",
					"Our team ruled on the clan war vs " + opp),
					join(noShow ? rd.lang().pick("노쇼 몰수", "No-show forfeit") : null, score(ours, rd.lang()),
							delta(t, rd.lang()), reason)));
		}
	}

	/** 일정 변경 · 취소 요청 → 상대 (WAR). type = RESCHEDULE · CANCEL. note = 요청한 팀이 쓴 글 그대로 */
	public void warRequest(UUID warId, UUID byTeam, String type, Instant proposedAt, String note, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		String by = clan(w.team(byTeam));
		war(w.other(byTeam), actor, "요청 보기", rd -> {
			Lang l = rd.lang();
			return "CANCEL".equals(type)
					? new Msg(l.pick(subject(by) + " 경기 취소를 요청했어요", by + " asked to cancel the match"),
							join(when(w.startsAt(), rd), Labels.of(note, l)))
					: new Msg(l.pick(subject(by) + " 경기 시각 변경을 요청했어요", by + " asked to change the match time"),
							when(w.startsAt(), rd) + " → " + when(proposedAt, rd));
		});
	}

	/** 요청에 답함 → 요청한 팀 (WAR) */
	public void warRequestAnswered(UUID warId, UUID requesterTeam, String type, boolean accepted, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		boolean cancel = "CANCEL".equals(type);
		String opp = clan(w.other(requesterTeam));
		war(w.team(requesterTeam), actor, "클랜대전 보기", rd -> rd.lang() == Lang.EN
				? new Msg(opp + " " + (accepted ? "accepted" : "declined") + " your request to "
						+ (cancel ? "cancel the match" : "change the match time"),
						accepted && !cancel ? "New match time " + when(w.startsAt(), rd) : null)
				: new Msg(subject(opp) + " " + (cancel ? "경기 취소" : "경기 시각 변경") + " 요청을 " + (accepted ? "수락" : "거절")
						+ "했어요", accepted && !cancel ? "새 경기 시각 " + when(w.startsAt(), rd) : null));
	}

	/** 노쇼 신고 → 신고당한 팀 (WAR) */
	public void noShowReported(UUID warId, UUID reporterTeam, UUID actor) {
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		String by = clan(w.team(reporterTeam));
		war(w.other(reporterTeam), actor, "소명하기", rd -> rd.lang() == Lang.EN
				? new Msg(by + " reported a no-show · please respond within 24 hours",
						join(when(w.startsAt(), rd), Labels.en(w.format())))
				: new Msg(subject(by) + " 노쇼를 신고했어요 · 24시간 안에 소명해 주세요", join(when(w.startsAt(), rd), w.format())));
	}

	// ─────────── 지원 ───────────

	/** 새 지원자 → 구단 (POSTING) */
	public void applicationReceived(UUID applicationId, UUID actor) {
		ApplicationCtx a = repo.application(applicationId).orElse(null);
		if (a == null) {
			return;
		}
		notifications.sendIn(List.of(a.orgOwnerUserId()), actor, POSTING,
				"/me/org/postings/" + a.postingId() + "/applicants", "지원자 보기",
				rd -> new Msg(rd.lang().pick("「" + a.postingTitle() + "」에 새 지원자가 있어요",
						"New applicant for " + q(a.postingTitle())),
						join(a.nickname(), Labels.of(a.position(), rd.lang()), Labels.of(a.tier(), rd.lang()))),
				new Extras(a.contactEmail(), null, null, null)); // 이메일은 공고 연락 이메일로 (없으면 로그인 이메일)
	}

	/**
	 * 7일 넘게 검토 중인 지원 → 구단 (POSTING, #181). 공고마다 한 번에 묶어서, 지원마다 한 번만 (ApplicationReminderJob).
	 * 주소는 새 지원자 알림과 같음 → 구단이 지원자 화면을 열면 함께 읽음
	 */
	public void applicationsWaiting(UUID postingId, int count) {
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
	public void applicationResult(UUID applicationId, String status, boolean changed, UUID actor) {
		ApplicationCtx a = repo.application(applicationId).orElse(null);
		if (a == null) {
			return;
		}
		boolean pass = "PASS".equals(status);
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

	// ─────────── 관리자 심사 (6-1) ───────────

	/** 구단 인증 승인 · 반려 → 구단 담당자 (NOTICE). 반려 본문 = 관리자가 보낸 안내문 그대로 */
	public void orgVerificationDecided(UUID orgOwnerUserId, boolean approved, String message, UUID actor) {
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
	public void clanReviewDecided(UUID leaderUserId, UUID clanId, String tag, String name, boolean addTeam,
			boolean approved, String message, UUID actor) {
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

	/** 클랜원 탈퇴 → 클랜장 · 운영진 (APPLY, 스위치대로). 탈퇴한 본인은 이미 명단에 없음 */
	public void clanMemberLeft(UUID clanId, String tag, String name, String nickname, UUID actor) {
		boolean anon = nickname == null || nickname.isBlank();
		String who = anon ? "클랜원" : nickname + "님";
		String clan = clan(tag, name);
		notifications.sendIn(repo.clanStaff(clanId), actor, APPLY, "/me/clan", "클랜 관리 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg((anon ? "A member" : nickname) + " left " + clan,
								"They've been removed from every game team roster.")
						: new Msg(who + "이 " + clan + "을 탈퇴했어요", "모든 게임 팀 명단에서 빠졌어요"));
	}

	// ─────────── 신고 (6-3) ───────────

	/**
	 * 신고 처리(숨김 · 경고 · 정지) → 대상 주인 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #41).
	 * 본문 = 관리자가 보낸 안내문 그대로, 숨긴 대상도 주인은 볼 수 있어서 대상 페이지로
	 */
	public void reportOwnerNotified(UUID ownerUserId, String href, String label, String message, UUID actor) {
		notifications.sendIn(owner(ownerUserId), actor, NOTICE, href, "내용 보기",
				rd -> new Msg(rd.lang().pick("「" + label + "」 신고 검토 결과를 알려드려요",
						"Report review result for " + q(Labels.en(label))), message),
				Extras.ALWAYS);
	}

	/** 처리 · 기각 → 그 묶음의 신고자 모두 (REPORT). 어떤 제재인지는 안 알림, 숨긴 대상은 404 라서 알림 목록으로 */
	public void reportDecided(Collection<UUID> reporters, String label, boolean resolved, UUID actor) {
		notifications.sendIn(reporters, actor, REPORT, "/notifications", "알림 보기", rd -> rd.lang() == Lang.EN
				? new Msg(resolved ? "We reviewed " + q(Labels.en(label)) + " you reported and took action"
						: "We reviewed " + q(Labels.en(label)) + " you reported, but it didn't break our policy",
						"Thank you for letting us know.")
				: resolved ? new Msg("신고하신 「" + label + "」을 검토해 조치했어요", "알려 주셔서 감사합니다")
						: new Msg("신고하신 「" + label + "」을 검토했지만 운영정책 위반이 아니었어요", "알려 주셔서 감사합니다"));
	}

	// ─────────── 회원 관리 (6-5) ───────────

	/** 경고 · 정지 → 회원. 관리자가 쓴 안내문 그대로. days = null 이면 경고, "PERM" 이면 영구 */
	public void memberSanctioned(UUID userId, String days, String message, UUID actor) {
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
	public void memberAutoSuspended(UUID userId, int warns, String days) {
		notifications.sendIn(List.of(userId), null, NOTICE, "/notifications", "알림 보기", rd -> rd.lang() == Lang.EN
				? new Msg(warns + " warnings have restricted your account for " + days + " days",
						"You can use it again automatically when the period ends. If you disagree, please contact our team.")
				: new Msg("경고 " + warns + "회가 쌓여 계정 이용이 " + days + "일간 제한되었어요",
						"기간이 끝나면 자동으로 다시 이용할 수 있어요. 이의가 있으시면 운영팀 문의로 연락해 주세요."),
				Extras.ALWAYS);
	}

	/** 운영팀이 프로필을 고침 → 회원 (#100). 사유 그대로, 디스코드 · 이메일은 회원 알림 설정대로 */
	public void memberProfileEdited(UUID userId, boolean org, String reason, UUID actor) {
		notifications.sendIn(List.of(userId), actor, NOTICE, org ? "/me/org/edit" : "/me/profile", "프로필 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg(org ? "Our team edited your team info" : "Our team edited your profile", "Reason: " + reason)
						: new Msg(org ? "운영팀이 구단 정보를 수정했어요" : "운영팀이 프로필을 수정했어요", "사유: " + reason));
	}

	/** 정지 해제 (관리자 · 기간 만료) → 회원. actor = null 이면 자동 */
	public void memberReleased(UUID userId, UUID actor) {
		notifications.sendIn(List.of(userId), actor, NOTICE, "/", "LFTALL 열기", rd -> rd.lang() == Lang.EN
				? new Msg("Your account restriction has been lifted", "You can use LFTALL again from now on.")
				: new Msg("계정 이용 제한이 풀렸어요", "지금부터 LFTALL 을 다시 이용할 수 있어요."), Extras.ALWAYS);
	}

	/** 운영팀 탈퇴 처리 → 회원 (로그인은 못 하니 사실상 DM · 이메일) */
	public void memberWithdrawn(UUID userId, UUID actor) {
		notifications.sendIn(List.of(userId), actor, NOTICE, "/", "LFTALL 열기", rd -> rd.lang() == Lang.EN
				? new Msg("Our team has closed your account",
						"Your personal data will be deleted in 30 days. If you disagree, please contact our team.")
				: new Msg("운영팀에서 탈퇴 처리했어요", "30일 뒤 개인정보가 삭제됩니다. 이의가 있으시면 운영팀 문의로 연락해 주세요."),
				Extras.ALWAYS);
	}

	/** 운영팀이 역할을 바꿈 → 회원 (#144). 세션이 끊겨서 DM · 이메일로도 (스위치 무시), 다시 로그인하면 새 역할 첫 화면 */
	public void memberRoleChanged(UUID userId, String label, String role, String reason, UUID actor) {
		String href = switch (role) {
			case "PLAYER" -> "/me/profile";
			case "ORG" -> "/me/org/edit";
			default -> "/";
		};
		String en = switch (role) {
			case "PLAYER" -> "Player";
			case "ORG" -> "Team";
			case "HOST" -> "Host";
			default -> label;
		};
		notifications.sendIn(List.of(userId), actor, NOTICE, href, "LFTALL 열기", rd -> rd.lang() == Lang.EN
				? new Msg("Your account type changed to " + en,
						"Log in again to use the " + en + " menu. Reason: " + reason)
				: new Msg("회원 종류가 " + label + ("ORG".equals(role) ? "으로" : "로") + " 바뀌었어요",
						"다시 로그인하면 " + label + " 메뉴로 이용할 수 있어요. 사유: " + reason),
				Extras.ALWAYS);
	}

	// ─────────── 공고 관리 (6-6) ───────────

	/**
	 * 관리자 숨김 · 강제 마감 → 구단 (NOTICE). 스위치와 상관없이 사이트 + DM + 이메일 (2026-10-13 결정, #47).
	 * 본문 = 관리자가 보낸 안내문 그대로, 숨긴 공고도 구단은 볼 수 있어서 공고 페이지로
	 */
	public void postingModerated(UUID orgOwnerUserId, UUID postingId, String title, boolean hidden, String message,
			UUID actor) {
		notifications.sendIn(owner(orgOwnerUserId), actor, NOTICE, "/postings/" + postingId, "공고 보기",
				rd -> new Msg(rd.lang() == Lang.EN
						? "Your posting " + q(title) + " was " + (hidden ? "hidden" : "closed") + " by our team"
						: "「" + title + "」 공고가 " + (hidden ? "비공개" : "마감") + " 처리됐어요", message),
				Extras.ALWAYS);
	}

	/** 숨김 해제 → 구단 */
	public void postingUnhidden(UUID orgOwnerUserId, UUID postingId, String title, UUID actor) {
		notifications.sendIn(owner(orgOwnerUserId), actor, NOTICE, "/postings/" + postingId, "공고 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg("Your posting " + q(title) + " is public again", "It shows in the job list again.")
						: new Msg("「" + title + "」 공고가 다시 공개됐어요", "지금부터 다시 공고 목록에 보여요."),
				Extras.ALWAYS);
	}

	/** 삭제 → 구단 (공고가 없어서 구단 관리로). 지원자에게는 안 보냄 */
	public void postingDeleted(UUID orgOwnerUserId, String title, UUID actor) {
		notifications.sendIn(owner(orgOwnerUserId), actor, NOTICE, "/me/org", "구단 관리 보기", rd -> rd.lang() == Lang.EN
				? new Msg("Your posting " + q(title) + " was deleted",
						"Under our policy, the posting and its applications were deleted. Please contact our team with any questions.")
				: new Msg("「" + title + "」 공고가 삭제됐어요",
						"운영정책에 따라 공고와 받은 지원이 삭제됐어요. 궁금한 점은 운영팀 문의로 연락해 주세요."),
				Extras.ALWAYS);
	}

	// ─────────── 대회 게시판 (#146) ───────────

	/** 승인 → 등록자 (NOTICE, 회원 스위치대로) */
	public void tournamentApproved(UUID userId, UUID id, String title, UUID actor) {
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + id, "대회 보기", rd -> rd.lang() == Lang.EN
				? new Msg("Your tournament post " + q(title) + " was approved", "It now shows on the tournament board.")
				: new Msg("「" + title + "」 대회 글이 승인됐어요", "지금부터 대회 게시판에 보여요."));
	}

	/** 반려 → 등록자 (사유 포함, 스위치 무시 사이트 + DM + 이메일). 고쳐서 다시 내면 다시 검토 */
	public void tournamentRejected(UUID userId, UUID id, String title, String reason, UUID actor) {
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + id, "글 고치기", rd -> rd.lang() == Lang.EN
				? new Msg("Your tournament post " + q(title) + " was declined",
						"Reason: " + reason + " · Edit and resubmit it and our team will check again.")
				: new Msg("「" + title + "」 대회 글이 반려됐어요", "사유: " + reason + " · 고쳐서 다시 올리면 운영팀이 다시 확인해요."),
				Extras.ALWAYS);
	}

	/** 관리자 구단 숨김 · 다시 보이기 → 구단 주인 (#193). 숨김은 스위치 무시 (사이트 + DM + 이메일) */
	public void orgHidden(UUID ownerUserId, boolean hidden, String reason, UUID actor) {
		notifications.sendIn(owner(ownerUserId), actor, NOTICE, "/me/org", "구단 관리", rd -> rd.lang() == Lang.EN
				? hidden ? new Msg("Your organization was hidden by our team",
						"Reason: " + reason + " · Your organization and its postings are hidden from others. Fix it and contact us.")
						: new Msg("Your organization is public again", "Your organization and its postings show again.")
				: hidden ? new Msg("구단이 비공개 처리됐어요",
						"사유: " + reason + " · 구단과 공고가 다른 사람에게 안 보여요. 고친 뒤 문의해 주세요.")
						: new Msg("구단이 다시 공개됐어요", "구단과 공고가 다시 보여요."),
				hidden ? Extras.ALWAYS : Extras.NONE);
	}

	/** 관리자 숨김 · 해제 → 등록자 (숨김은 스위치 무시) */
	public void tournamentHidden(UUID userId, UUID id, String title, boolean hidden, String reason, UUID actor) {
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + id, "대회 보기", rd -> rd.lang() == Lang.EN
				? hidden ? new Msg("Your tournament post " + q(title) + " was hidden", "Reason: " + reason)
						: new Msg("Your tournament post " + q(title) + " is public again",
								"It shows on the tournament board again.")
				: hidden ? new Msg("「" + title + "」 대회 글이 비공개 처리됐어요", "사유: " + reason)
						: new Msg("「" + title + "」 대회 글이 다시 공개됐어요", "지금부터 다시 대회 게시판에 보여요."),
				hidden ? Extras.ALWAYS : Extras.NONE);
	}

	/** 관리자 삭제 → 등록자 (글이 없어서 대회 게시판으로) */
	public void tournamentDeleted(UUID userId, String title, String reason, UUID actor) {
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments", "대회 게시판 보기", rd -> rd.lang() == Lang.EN
				? new Msg("Your tournament post " + q(title) + " was deleted", "Reason: " + reason)
				: new Msg("「" + title + "」 대회 글이 삭제됐어요", "사유: " + reason), Extras.ALWAYS);
	}

	/** 제보로 대회 글을 씀 → 제보한 회원 (#150) */
	public void tournamentTipUsed(UUID userId, UUID tournamentId, String title, UUID actor) {
		notifications.sendIn(owner(userId), actor, NOTICE, "/tournaments/" + tournamentId, "대회 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg("The tournament you shared is now posted", q(title) + " · Thanks for letting us know.")
						: new Msg("공유해 주신 대회가 올라갔어요", "「" + title + "」 · 알려 주셔서 고마워요."));
	}

	/** 제보를 닫음 (중복 · 가짜 등) → 제보한 회원 (#150) */
	public void tournamentTipClosed(UUID userId, String reason, UUID actor) {
		notifications.sendIn(owner(userId), actor, NOTICE, "/me/tournaments", "공유한 대회 보기",
				rd -> rd.lang() == Lang.EN
						? new Msg("We decided not to post the tournament you shared", "Reason: " + reason)
						: new Msg("공유해 주신 대회는 올리지 않기로 했어요", "사유: " + reason));
	}

	/**
	 * 관리자 확인이 필요한 대회 글 → 활성 관리자 전원 (2026-12-02 결정: 사이드바 배지 + 디스코드 DM).
	 * 스위치 무시하고 DM 만 (이메일 없음), 디스코드를 연결한 관리자에게만 감. 관리자 알림은 한국어만 (L-4)
	 */
	public void tournamentNeedsReview(Collection<UUID> adminUserIds, String title, String what, UUID actor) {
		notifications.send(adminUserIds, actor, NOTICE, "/admin/tournaments", "확인하기",
				z -> new Msg(what + " · 「" + title + "」", "원문 링크를 열어 확인해 주세요."),
				new Extras(null, null, null, null, true, false, true));
	}

	// ─────────── 서비스 공지 (6-7) ───────────

	private static final Map<String, String> NOTICE_KINDS = Map.of("MAINT", "점검", "UPDATE", "업데이트", "POLICY",
			"정책 변경", "EVENT", "이벤트");

	/** 공지 게시 → 받는 사람 (NOTICE). 제목 앞에 [종류], 본문 첫 줄 (80자). 제목 · 본문은 관리자가 쓴 그대로 */
	public void noticePublished(Collection<UUID> to, UUID noticeId, String kind, String title, String body,
			boolean email, boolean dm, UUID actor) {
		String first = body == null ? "" : body.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst()
				.orElse("");
		String preview = first.length() > 80 ? first.substring(0, 80) + "…" : first;
		String kindKo = NOTICE_KINDS.getOrDefault(kind, "공지");
		notifications.sendIn(to, actor, NOTICE, "/notices/" + noticeId, "공지 보기",
				rd -> new Msg("[" + Labels.of(kindKo, rd.lang()) + "] " + title, preview.isEmpty() ? null : preview),
				Extras.only(email, dm));
	}

	// ─────────── 문구 ───────────

	/** 받을 구단 계정 — 운영자가 대신 만든 구단(#110)은 주인이 없어서 아무에게도 안 보냄 */
	private static List<UUID> owner(UUID ownerUserId) {
		return ownerUserId == null ? List.of() : List.of(ownerUserId);
	}

	private void war(WarTeam t, UUID actor, String cta, Function<Reader, Msg> text) {
		notifications.sendIn(repo.teamStaff(t.id()), actor, WAR, WAR_HREF, cta, text);
	}

	private static String inbox(RequestCtx r) {
		return "/inbox?id=" + r.id();
	}

	/** 10.11(토) 20:00 KST — 받는 사람 시간대 */
	static String when(Instant at, ZoneId zone) {
		if (at == null) {
			return null;
		}
		var t = at.atZone(zone);
		return t.format(DAY) + "(" + t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN) + ") "
				+ t.format(TIME) + " " + t.format(ZONE).replace("GMT", "UTC");
	}

	/** 10.11(토) 20:00 KST · 영어는 Oct 11 (Sat) 20:00 KST — 받는 사람 시간대 · 언어 */
	static String when(Instant at, Reader r) {
		if (at == null || r.lang() == Lang.KO) {
			return when(at, r.zone());
		}
		var t = at.atZone(r.zone());
		return t.format(DAY_EN) + " (" + t.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + ") "
				+ t.format(TIME) + " " + t.format(ZONE).replace("GMT", "UTC");
	}

	/** 영어 문구의 제목 따옴표 — “제목” */
	static String q(String title) {
		return "\u201C" + title + "\u201D";
	}

	/** 우리 기준 점수 + 승패 — "우리 기준 3 : 2 승" · "Your side 3 : 2 · Win" */
	private static String score(String ours, Lang l) {
		return l == Lang.EN ? "Your side " + ours + (wins(ours) ? " · Win" : " · Loss")
				: "우리 기준 " + ours + (wins(ours) ? " 승" : " 패");
	}

	/** 레이팅 변화 — "레이팅 +12" · "Rating +12" (리그전이 아니면 null) */
	private static String delta(WarTeam t, Lang l) {
		return t.delta() == null ? null : l.pick("레이팅 ", "Rating ") + (t.delta() >= 0 ? "+" : "") + t.delta();
	}

	private static String clan(WarTeam t) {
		return clan(t.tag(), t.clanName());
	}

	private static String clan(String tag, String name) {
		return tag == null ? Objects.requireNonNullElse(name, "") : "[" + tag + "] " + name;
	}

	/** 이름 + 이/가 */
	static String subject(String name) {
		return name + (batchim(name) ? "이" : "가");
	}

	/** 이름 + 와/과 */
	static String with(String name) {
		return name + (batchim(name) ? "과" : "와");
	}

	/** 마지막 글자가 받침 있는 한글인지 (영문 · 숫자는 받침 없음으로 봄) */
	private static boolean batchim(String s) {
		if (s == null || s.isEmpty()) {
			return false;
		}
		char c = s.charAt(s.length() - 1);
		return c >= 0xAC00 && c <= 0xD7A3 && (c - 0xAC00) % 28 != 0;
	}

	/** null · 빈 값을 빼고 " · " 로 이음 (다 비면 null) */
	static String join(String... parts) {
		String s = Stream.of(parts).filter(p -> p != null && !p.isBlank()).collect(Collectors.joining(" · "));
		return s.isEmpty() ? null : s;
	}

	private static String gameLabel(String code) {
		try {
			return Game.valueOf(code).label();
		}
		catch (RuntimeException e) {
			return Objects.requireNonNullElse(code, "");
		}
	}

	/** "3 : 2" → "2 : 3" */
	private static String flip(String score) {
		String[] p = score.split(" : ");
		return p.length == 2 ? p[1] + " : " + p[0] : score;
	}

	private static boolean wins(String score) {
		String[] p = score.split(" : ");
		return p.length == 2 && Integer.parseInt(p[0].trim()) > Integer.parseInt(p[1].trim());
	}

}
