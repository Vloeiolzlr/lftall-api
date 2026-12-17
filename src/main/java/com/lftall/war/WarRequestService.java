package com.lftall.war;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.war.WarAccess.Side;
import com.lftall.war.WarDtos.AnswerForm;
import com.lftall.war.WarDtos.CancelForm;
import com.lftall.war.WarDtos.ExplainForm;
import com.lftall.war.WarDtos.NoShowForm;
import com.lftall.war.WarDtos.RescheduleForm;
import com.lftall.war.WarRepository.WarRow;
import com.lftall.war.WarRequestRepository.NoShowRow;
import com.lftall.war.WarRequestRepository.RequestRow;

/**
 * 클랜대전 일정 변경 · 취소 · 노쇼 (2026-10-12 결정, #27)
 * - 역제안: 받은 신청에 다른 시각으로 → 역제안한 팀이 보낸 쪽(OUTGOING), 답 기한 다시 48시간(새 경기 시각이 더 빠르면 그때),
 *   몇 번이든 주고받을 수 있음
 * - 일정 변경 · 취소 요청: 잡힌 경기(SCHEDULED)의 시작 전, 한 경기에 대기 중 하나. 기한 = 24시간 또는 경기 시각 중 빠른 쪽
 *   (취소는 경기 2시간 전까지). 동의하면 시각이 바뀌거나 CANCELED (기록 · 레이팅에 안 남음), 만료되면 원래 일정
 * - 바꾸려는 시각: 한국 날짜로 내일 ~ 14일 뒤
 * - 노쇼 신고: 잡힌 경기에서 경기 시각 ~ 24시간 안, 아무도 결과를 안 넣었을 때, 스크린샷 1장 이상 → DISPUTE.
 *   신고당한 팀이 24시간 안에 소명하면 운영팀 판정, 안 하면 몰수승 (레이팅 · 승패 · 배치 반영, 선수 경기 수는 안 셈)
 * 알림 (#33): 일정 변경 · 취소 요청 · 노쇼 신고 → 상대 팀, 답 → 요청한 팀, 몰수승 확정 → 양쪽. 역제안 · 철회 · 만료는 없음
 */
@Service
public class WarRequestService {

	private static final Duration PROPOSAL_ANSWER = Duration.ofHours(48);
	private static final Duration REQUEST_ANSWER = Duration.ofHours(24);
	private static final Duration CANCEL_CUTOFF = Duration.ofHours(2);
	private static final Duration NO_SHOW_WINDOW = Duration.ofHours(24);
	private static final int MESSAGE_MAX = 300;
	private static final int REASON_MAX = 100;
	private static final int TEXT_MAX = 1000;

	private final WarAccess access;
	private final WarResultService results;
	private final WarRepository warRows;
	private final WarRequestRepository requests;
	private final ApplicationEventPublisher events;

	public WarRequestService(WarAccess access, WarResultService results, WarRepository warRows,
			WarRequestRepository requests, ApplicationEventPublisher events) {
		this.access = access;
		this.results = results;
		this.warRows = warRows;
		this.requests = requests;
		this.events = events;
	}

	// ─────────── 일정 변경 · 역제안 ───────────

	/** POST /api/clan-wars/{id}/reschedule — 받은 신청이면 역제안, 잡힌 경기면 일정 변경 요청 */
	@Transactional
	public void reschedule(String warId, AuthSession viewer, RescheduleForm form) {
		Side s = access.side(warId, viewer);
		WarRow w = s.war();
		Instant now = Instant.now();
		Instant at = form == null ? null : form.at();
		if (!WarRules.inRescheduleRange(at, now)) {
			throw invalid("바꿀 시각은 내일부터 " + WarRules.RESCHEDULE_DAYS_MAX + "일 뒤까지 고를 수 있습니다");
		}
		String message = text(form.message(), MESSAGE_MAX, "메시지");
		if (w.proposalOpen(now)) {
			if (s.sideA()) {
				throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_INCOMING", "받은 신청에만 역제안할 수 있습니다");
			}
			warRows.counter(w.id(), s.team().id(), w.teamA(), at, message);
			return;
		}
		requireScheduled(w, now);
		Instant expires = earlier(now.plus(REQUEST_ANSWER), w.startsAt());
		requests.insert(w.id(), WarRequestType.RESCHEDULE, s.team().id(), at, message, expires);
		events.publishEvent(new WarEvents.ChangeRequested(
				w.id(), s.team().id(), WarRequestType.RESCHEDULE, at, message, viewer.userId()));
	}

	// ─────────── 취소 요청 ───────────

	/** POST /api/clan-wars/{id}/cancel-request — 경기 2시간 전까지만 */
	@Transactional
	public void requestCancel(String warId, AuthSession viewer, CancelForm form) {
		Side s = access.side(warId, viewer);
		WarRow w = s.war();
		Instant now = Instant.now();
		requireScheduled(w, now);
		Instant cutoff = w.startsAt().minus(CANCEL_CUTOFF);
		if (!now.isBefore(cutoff)) {
			throw new ApiException(HttpStatus.CONFLICT, "CANCEL_TOO_LATE", "경기 2시간 전부터는 취소를 요청할 수 없습니다");
		}
		String reason = text(form == null ? null : form.reason(), REASON_MAX, "취소 사유");
		if (reason == null) {
			throw invalid("취소 사유를 골라 주세요");
		}
		requests.insert(w.id(), WarRequestType.CANCEL, s.team().id(), null, reason, earlier(now.plus(REQUEST_ANSWER), cutoff));
		events.publishEvent(new WarEvents.ChangeRequested(
				w.id(), s.team().id(), WarRequestType.CANCEL, null, reason, viewer.userId()));
	}

	// ─────────── 답 · 철회 ───────────

	/** POST /api/clan-wars/{id}/request/answer — 상대가 보낸 요청에만 */
	@Transactional
	public void answer(String warId, AuthSession viewer, AnswerForm form) {
		Side s = access.side(warId, viewer);
		if (form == null || form.accept() == null) {
			throw invalid("accept 가 필요합니다");
		}
		RequestRow r = requests.pending(s.war().id())
			.filter(x -> !x.byTeam().equals(s.team().id()))
			.orElseThrow(() -> noRequest("답할 요청이 없습니다"));
		if (!form.accept()) {
			requests.close(r.id(), WarRequestStatus.DECLINED);
		}
		else {
			requests.close(r.id(), WarRequestStatus.ACCEPTED);
			if (r.type() == WarRequestType.CANCEL) {
				warRows.setState(s.war().id(), WarState.CANCELED);
			}
			else {
				warRows.reschedule(s.war().id(), r.proposedAt());
			}
		}
		events.publishEvent(new WarEvents.ChangeAnswered(
				s.war().id(), r.byTeam(), r.type(), form.accept(), viewer.userId()));
	}

	/** DELETE /api/clan-wars/{id}/request — 내가 보낸 요청 철회 */
	@Transactional
	public void withdraw(String warId, AuthSession viewer) {
		Side s = access.side(warId, viewer);
		RequestRow r = requests.pending(s.war().id())
			.filter(x -> x.byTeam().equals(s.team().id()))
			.orElseThrow(() -> noRequest("철회할 요청이 없습니다"));
		requests.close(r.id(), WarRequestStatus.WITHDRAWN);
	}

	// ─────────── 노쇼 ───────────

	/** POST /api/clan-wars/{id}/no-show — 경기 시각 ~ 24시간, 아무도 결과를 안 넣은 잡힌 경기 */
	@Transactional
	public void reportNoShow(String warId, AuthSession viewer, NoShowForm form) {
		Side s = access.side(warId, viewer);
		WarRow w = s.war();
		Instant now = Instant.now();
		if (w.state() != WarState.SCHEDULED || now.isBefore(w.startsAt())
				|| !now.isBefore(w.startsAt().plus(NO_SHOW_WINDOW))) {
			throw new ApiException(HttpStatus.CONFLICT, "NO_SHOW_NOT_ALLOWED",
					"경기 시각부터 24시간 안, 결과를 넣기 전에만 노쇼를 신고할 수 있습니다");
		}
		List<String> shots = access.screenshots(viewer, form == null ? null : form.screenshots());
		if (shots.isEmpty()) {
			throw invalid("스크린샷을 1장 이상 올려 주세요");
		}
		String text = text(form.text(), TEXT_MAX, "설명");
		warRows.insertEvidence(w.id(), s.team().id(), EvidenceKind.NOSHOW, text, shots);
		requests.openNoShow(w.id());
		events.publishEvent(new WarEvents.NoShowReported(w.id(), s.team().id(), viewer.userId()));
	}

	/** POST /api/clan-wars/{id}/no-show/explain — 신고당한 팀이 24시간 안에 한 번 */
	@Transactional
	public void explain(String warId, AuthSession viewer, ExplainForm form) {
		Side s = access.side(warId, viewer);
		NoShowRow n = requests.noShow(s.war().id()).orElse(null);
		if (n == null || n.status() != DisputeStatus.OPEN || s.team().id().equals(n.reporterTeam()) || n.explained()
				|| !Instant.now().isBefore(n.explainUntil())) {
			throw new ApiException(HttpStatus.CONFLICT, "EXPLAIN_NOT_ALLOWED", "소명할 수 있는 노쇼 신고가 없습니다");
		}
		String text = text(form == null ? null : form.text(), TEXT_MAX, "소명");
		if (text == null) {
			throw invalid("소명 내용을 써 주세요");
		}
		warRows.insertEvidence(s.war().id(), s.team().id(), EvidenceKind.EXPLAIN, text, access.screenshots(viewer, form.screenshots()));
	}

	/** WarJob: 소명 없이 24시간이 지난 노쇼 신고 → 신고한 팀 몰수승 */
	@Transactional
	public boolean forfeit(UUID warId) {
		WarRow w = warRows.lock(warId).orElse(null);
		NoShowRow n = requests.noShow(warId).orElse(null);
		if (w == null || n == null || w.state() != WarState.DISPUTE || n.status() != DisputeStatus.OPEN || n.explained()
				|| n.explainUntil().isAfter(Instant.now())) {
			return false;
		}
		String win = WarRules.forfeitScore(w.format());
		boolean aWon = w.teamA().equals(n.reporterTeam());
		String scoreA = aWon ? win : WarRules.flip(win);
		requests.decideForfeit(warId, aWon ? "A" : "B", scoreA);
		results.finish(w, scoreA, false);
		events.publishEvent(new WarEvents.Confirmed(warId, null, true));
		return true;
	}

	// ─────────── 안쪽 ───────────

	/** 잡힌 경기의 시작 전 + 대기 중인 요청 없음 */
	private void requireScheduled(WarRow w, Instant now) {
		if (w.state() != WarState.SCHEDULED || !now.isBefore(w.startsAt())) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_NOT_SCHEDULED", "시작 전인 잡힌 경기만 바꾸거나 취소할 수 있습니다");
		}
		if (requests.pending(w.id()).isPresent()) {
			throw new ApiException(HttpStatus.CONFLICT, "WAR_REQUEST_PENDING", "답을 기다리는 요청이 이미 있습니다");
		}
	}

	/** 앞뒤 공백 제거, 비면 null, 너무 길면 400 */
	private static String text(String value, int max, String label) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String v = value.strip();
		if (v.length() > max) {
			throw invalid(label + "은(는) " + max + "자까지입니다");
		}
		return v;
	}

	private static Instant earlier(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}

	private static ApiException noRequest(String message) {
		return new ApiException(HttpStatus.CONFLICT, "WAR_NO_REQUEST", message);
	}

}
