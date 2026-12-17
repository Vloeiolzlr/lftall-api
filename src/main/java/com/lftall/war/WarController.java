package com.lftall.war;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.war.WarDtos.AnswerForm;
import com.lftall.war.WarDtos.CancelForm;
import com.lftall.war.WarDtos.ClanWarData;
import com.lftall.war.WarDtos.ExplainForm;
import com.lftall.war.WarDtos.LineupForm;
import com.lftall.war.WarDtos.NoShowForm;
import com.lftall.war.WarDtos.ReportForm;
import com.lftall.war.WarDtos.RescheduleForm;

/**
 * 클랜대전 기본 (#25) · 일정 변경 · 취소 · 노쇼 (#27) — 대전 만들기(POST /api/clan-wars)는 게시판 단계에서
 * GET    /api/clan-wars/me            → ClanWarData (클랜장 · 운영진 · 팀장, 아니면 404)
 * POST   /api/clan-wars/{id}/accept   → 204 (받은 신청)
 * POST   /api/clan-wars/{id}/decline  → 204 (받은 신청)
 * DELETE /api/clan-wars/{id}          → 204 (보낸 신청 취소)
 * PUT    /api/clan-wars/{id}/lineup   → 204 { members }
 * POST   /api/clan-wars/{id}/report   → 204 { score, screenshots }
 * POST   /api/clan-wars/{id}/reschedule       → 204 { at, message } (받은 신청이면 역제안, 잡힌 경기면 변경 요청)
 * POST   /api/clan-wars/{id}/cancel-request   → 204 { reason }
 * POST   /api/clan-wars/{id}/request/answer   → 204 { accept }
 * DELETE /api/clan-wars/{id}/request          → 204 (내 요청 철회)
 * POST   /api/clan-wars/{id}/no-show          → 204 { text, screenshots }
 * POST   /api/clan-wars/{id}/no-show/explain  → 204 { text, screenshots } (신고당한 팀의 소명, #27 에서 추가)
 */
@RestController
public class WarController {

	private final WarService wars;
	private final WarResultService results;
	private final WarRequestService requests;

	public WarController(WarService wars, WarResultService results, WarRequestService requests) {
		this.wars = wars;
		this.results = results;
		this.requests = requests;
	}

	@GetMapping("/api/clan-wars/me")
	@PreAuthorize("isAuthenticated()")
	public ClanWarData me(@AuthenticationPrincipal AuthSession me) {
		return wars.me(me);
	}

	@PostMapping("/api/clan-wars/{id}/accept")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void accept(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		wars.accept(id, me);
	}

	@PostMapping("/api/clan-wars/{id}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void decline(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		wars.decline(id, me);
	}

	@DeleteMapping("/api/clan-wars/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		wars.cancel(id, me);
	}

	@PutMapping("/api/clan-wars/{id}/lineup")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void lineup(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody LineupForm form) {
		wars.saveLineup(id, me, form);
	}

	@PostMapping("/api/clan-wars/{id}/report")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void report(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody ReportForm form) {
		results.report(id, me, form);
	}

	@PostMapping("/api/clan-wars/{id}/reschedule")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reschedule(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody RescheduleForm form) {
		requests.reschedule(id, me, form);
	}

	@PostMapping("/api/clan-wars/{id}/cancel-request")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancelRequest(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody CancelForm form) {
		requests.requestCancel(id, me, form);
	}

	@PostMapping("/api/clan-wars/{id}/request/answer")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void answer(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody AnswerForm form) {
		requests.answer(id, me, form);
	}

	@DeleteMapping("/api/clan-wars/{id}/request")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void withdraw(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		requests.withdraw(id, me);
	}

	@PostMapping("/api/clan-wars/{id}/no-show")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void noShow(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody NoShowForm form) {
		requests.reportNoShow(id, me, form);
	}

	@PostMapping("/api/clan-wars/{id}/no-show/explain")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void explain(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody ExplainForm form) {
		requests.explain(id, me, form);
	}

}
