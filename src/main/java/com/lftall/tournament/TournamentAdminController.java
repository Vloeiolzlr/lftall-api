package com.lftall.tournament;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminService;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.tournament.TournamentAdminService.AdminTournament;
import com.lftall.tournament.TournamentAdminService.MemoBody;
import com.lftall.tournament.TournamentAdminService.ReasonBody;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 대회 게시판 관리 (#146) — /api/admin/** 라 SecurityConfig 에서 ADMIN 만, 아니면 404
 * GET    /api/admin/tournaments?status=        → AdminTournament[] (최대 200)
 * POST   /api/admin/tournaments/{id}/approve   { memo? }  → 204 (대기 · 반려 → 공개, 또는 "수정됨" 확인)
 * POST   /api/admin/tournaments/{id}/reject    { reason } → 204 (대기 글만)
 * POST   /api/admin/tournaments/{id}/hide      { reason } → 204
 * POST   /api/admin/tournaments/{id}/unhide    { memo? }  → 204
 * DELETE /api/admin/tournaments/{id}           { reason } → 204 (최고관리자만)
 */
@RestController
@RequestMapping("/api/admin/tournaments")
public class TournamentAdminController {

	private final AdminService admins;
	private final TournamentAdminService tournaments;

	public TournamentAdminController(AdminService admins, TournamentAdminService tournaments) {
		this.admins = admins;
		this.tournaments = tournaments;
	}

	@GetMapping
	public List<AdminTournament> list(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return tournaments.list(status);
	}

	@PostMapping("/{id}/approve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void approve(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		tournaments.approve(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@PostMapping("/{id}/reject")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reject(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ReasonBody body, HttpServletRequest req) {
		tournaments.reject(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/{id}/hide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void hide(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ReasonBody body, HttpServletRequest req) {
		tournaments.hide(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/{id}/unhide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void unhide(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		tournaments.unhide(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ReasonBody body, HttpServletRequest req) {
		tournaments.delete(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	private static UUID uuid(String id) {
		return TournamentService.uuid(id);
	}

}
