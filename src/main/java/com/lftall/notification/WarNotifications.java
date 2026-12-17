package com.lftall.notification;

import static com.lftall.notification.NotificationDtos.WAR;
import static com.lftall.notification.NotificationTexts.WAR_HREF;
import static com.lftall.notification.NotificationTexts.clan;
import static com.lftall.notification.NotificationTexts.delta;
import static com.lftall.notification.NotificationTexts.flip;
import static com.lftall.notification.NotificationTexts.join;
import static com.lftall.notification.NotificationTexts.score;
import static com.lftall.notification.NotificationTexts.subject;
import static com.lftall.notification.NotificationTexts.when;
import static com.lftall.notification.NotificationTexts.with;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.lftall.common.Labels;
import com.lftall.common.Lang;
import com.lftall.notification.NotificationService.Msg;
import com.lftall.notification.NotificationService.Reader;
import com.lftall.notification.NotifierRepository.WarCtx;
import com.lftall.notification.NotifierRepository.WarTeam;
import com.lftall.war.WarEvents;
import com.lftall.war.WarRequestType;

/**
 * 클랜대전 알림 (WAR) — WarEvents 를 듣고 받는 사람 · 문구를 정해 사이트 알림 + DM · 이메일을 쌓음 (#207).
 * 일반 {@code @EventListener} 라서 발행한 서비스와 같은 트랜잭션에서 돎 → 본 작업이 실패하면 알림도 안 남음.
 * 실제 발송은 DeliveryJob 이 커밋 뒤에 함
 */
@Component
class WarNotifications {

	private final NotificationService notifications;
	private final NotifierRepository repo;

	WarNotifications(NotificationService notifications, NotifierRepository repo) {
		this.notifications = notifications;
		this.repo = repo;
	}

	/** 경기가 잡힘 → 양쪽 (WAR) */
	@EventListener
	void warScheduled(WarEvents.Scheduled e) {
		UUID warId = e.warId();
		UUID actor = e.actor();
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
	@EventListener
	void warReported(WarEvents.Reported e) {
		UUID warId = e.warId();
		UUID reporterTeam = e.reporterTeam();
		UUID actor = e.actor();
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
	@EventListener
	void warConfirmed(WarEvents.Confirmed e) {
		UUID warId = e.warId();
		UUID actor = e.actor();
		boolean forfeit = e.forfeit();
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
	@EventListener
	void warDisputed(WarEvents.Disputed e) {
		UUID warId = e.warId();
		UUID actor = e.actor();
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
	@EventListener
	void warJudged(WarEvents.Judged e) {
		UUID warId = e.warId();
		boolean voided = e.voided();
		boolean noShow = e.noShow();
		String reason = e.reason();
		UUID actor = e.actor();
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
	@EventListener
	void warRequest(WarEvents.ChangeRequested e) {
		UUID warId = e.warId();
		UUID byTeam = e.byTeam();
		WarRequestType type = e.type();
		Instant proposedAt = e.proposedAt();
		String note = e.note();
		UUID actor = e.actor();
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		String by = clan(w.team(byTeam));
		war(w.other(byTeam), actor, "요청 보기", rd -> {
			Lang l = rd.lang();
			return type == WarRequestType.CANCEL
					? new Msg(l.pick(subject(by) + " 경기 취소를 요청했어요", by + " asked to cancel the match"),
							join(when(w.startsAt(), rd), Labels.of(note, l)))
					: new Msg(l.pick(subject(by) + " 경기 시각 변경을 요청했어요", by + " asked to change the match time"),
							when(w.startsAt(), rd) + " → " + when(proposedAt, rd));
		});
	}

	/** 요청에 답함 → 요청한 팀 (WAR) */
	@EventListener
	void warRequestAnswered(WarEvents.ChangeAnswered e) {
		UUID warId = e.warId();
		UUID requesterTeam = e.requesterTeam();
		WarRequestType type = e.type();
		boolean accepted = e.accepted();
		UUID actor = e.actor();
		WarCtx w = repo.war(warId).orElse(null);
		if (w == null) {
			return;
		}
		boolean cancel = type == WarRequestType.CANCEL;
		String opp = clan(w.other(requesterTeam));
		war(w.team(requesterTeam), actor, "클랜대전 보기", rd -> rd.lang() == Lang.EN
				? new Msg(opp + " " + (accepted ? "accepted" : "declined") + " your request to "
						+ (cancel ? "cancel the match" : "change the match time"),
						accepted && !cancel ? "New match time " + when(w.startsAt(), rd) : null)
				: new Msg(subject(opp) + " " + (cancel ? "경기 취소" : "경기 시각 변경") + " 요청을 " + (accepted ? "수락" : "거절")
						+ "했어요", accepted && !cancel ? "새 경기 시각 " + when(w.startsAt(), rd) : null));
	}

	/** 노쇼 신고 → 신고당한 팀 (WAR) */
	@EventListener
	void noShowReported(WarEvents.NoShowReported e) {
		UUID warId = e.warId();
		UUID reporterTeam = e.reporterTeam();
		UUID actor = e.actor();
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

	private void war(WarTeam t, UUID actor, String cta, Function<Reader, Msg> text) {
		notifications.sendIn(repo.teamStaff(t.id()), actor, WAR, WAR_HREF, cta, text);
	}

}
