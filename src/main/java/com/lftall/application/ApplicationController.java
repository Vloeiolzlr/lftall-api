package com.lftall.application;

import java.net.URI;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.application.ApplicationDtos.Applied;
import com.lftall.application.ApplicationDtos.ApplicationItem;
import com.lftall.application.ApplicationDtos.ApplyRequest;
import com.lftall.application.ApplicationDtos.GuestApplyRequest;
import com.lftall.application.ApplicationDtos.MemoRequest;
import com.lftall.application.ApplicationDtos.MyApplication;
import com.lftall.application.ApplicationDtos.Notified;
import com.lftall.application.ApplicationDtos.StatusRequest;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 선수
 * POST   /api/postings/{id}/applications     → 201 { applicationId, appliedAt } (PLAYER 만)
 * GET    /api/postings/{id}/applications/me  → MyApplication (지원 중이 아니면 404)
 * DELETE /api/postings/{id}/applications/me  → 204 (지원 취소)
 * 비회원 (#231, 로그인 없이 — SecurityConfig 에서 열림)
 * POST   /api/postings/{id}/applications/guest → 201 { applicationId, appliedAt } (질문 있는 공고만)
 * 구단 (공고를 올린 구단만)
 * GET    /api/org/postings/{id}/applications → ApplicationItem[] (취소 제외, 최근 지원순)
 * PATCH  /api/org/postings/{postingId}/applications/{applicationId}      → { notified }
 * PUT    /api/org/postings/{postingId}/applications/{applicationId}/memo → 204
 * 지원서 파일 (#102)
 * GET    /api/applications/files/{id} → 302 서명 URL (올린 본인 · 그 지원을 받은 구단만, 아니면 404)
 * GET 은 SecurityConfig 에서 열려 있음 → 여기서 로그인 확인. 나머지는 로그인 필요 → me 는 항상 있음
 */
@RestController
public class ApplicationController {

	private final ApplicationService applications;

	public ApplicationController(ApplicationService applications) {
		this.applications = applications;
	}

	@PostMapping("/api/postings/{id}/applications")
	@ResponseStatus(HttpStatus.CREATED)
	public Applied apply(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody(required = false) ApplyRequest body) {
		return applications.apply(id, body, me);
	}

	@PostMapping("/api/postings/{id}/applications/guest")
	@ResponseStatus(HttpStatus.CREATED)
	public Applied applyGuest(@PathVariable String id, @RequestBody(required = false) GuestApplyRequest body,
			HttpServletRequest req) {
		return applications.applyGuest(id, body, req.getRemoteAddr()); // 웹 프록시 뒤 실제 IP (WebProxyClientIpFilter)
	}

	@GetMapping("/api/postings/{id}/applications/me")
	public MyApplication mine(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return applications.mine(id, loggedIn(me));
	}

	@DeleteMapping("/api/postings/{id}/applications/me")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		applications.cancel(id, me);
	}

	@GetMapping("/api/org/postings/{id}/applications")
	public List<ApplicationItem> list(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return applications.list(id, loggedIn(me));
	}

	@PatchMapping("/api/org/postings/{postingId}/applications/{applicationId}")
	public Notified setStatus(@PathVariable String postingId, @PathVariable String applicationId,
			@AuthenticationPrincipal AuthSession me, @RequestBody StatusRequest body) {
		return applications.setStatus(postingId, applicationId, body.status(), me);
	}

	@PutMapping("/api/org/postings/{postingId}/applications/{applicationId}/memo")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void saveMemo(@PathVariable String postingId, @PathVariable String applicationId,
			@AuthenticationPrincipal AuthSession me, @RequestBody MemoRequest body) {
		applications.saveMemo(postingId, applicationId, body.memo(), me);
	}

	@GetMapping("/api/applications/files/{id}")
	public ResponseEntity<Void> applyFile(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return ResponseEntity.status(HttpStatus.FOUND)
				.location(URI.create(applications.applyFile(id, loggedIn(me)))).build();
	}

	private static AuthSession loggedIn(AuthSession me) {
		if (me == null) {
			throw ApiException.unauthorized();
		}
		return me;
	}

}
