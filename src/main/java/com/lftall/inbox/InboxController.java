package com.lftall.inbox;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.inbox.InboxDtos.InboxCount;
import com.lftall.inbox.InboxDtos.InboxItem;

/**
 * 신청함 (#31) — 모두 로그인 필요
 * GET    /api/inbox              → InboxItem[] (받은 · 보낸, 최신순. 열면 읽음 처리)
 * GET    /api/inbox/count        → { pending } (답하지 않은 받은 신청 수, 헤더 배지)
 * POST   /api/inbox/{id}/accept  → 204 (받은 쪽. 상대 구함이면 클랜대전 SCHEDULED)
 * POST   /api/inbox/{id}/decline → 204 (받은 쪽. 신청한 쪽에는 CLOSED)
 * DELETE /api/inbox/{id}         → 204 (보낸 쪽, 대기 중일 때만)
 */
@RestController
public class InboxController {

	private final InboxService inbox;

	public InboxController(InboxService inbox) {
		this.inbox = inbox;
	}

	// GET 은 SecurityConfig 에서 열려 있어서 여기서 로그인 확인
	@GetMapping("/api/inbox")
	@PreAuthorize("isAuthenticated()")
	public List<InboxItem> list(@AuthenticationPrincipal AuthSession me) {
		return inbox.list(me);
	}

	@GetMapping("/api/inbox/count")
	@PreAuthorize("isAuthenticated()")
	public InboxCount count(@AuthenticationPrincipal AuthSession me) {
		return inbox.count(me);
	}

	@PostMapping("/api/inbox/{id}/accept")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void accept(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		inbox.accept(id, me);
	}

	@PostMapping("/api/inbox/{id}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void decline(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		inbox.decline(id, me);
	}

	@DeleteMapping("/api/inbox/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		inbox.cancel(id, me);
	}

}
