package com.lftall.tournament;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminService;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.Ids;
import com.lftall.tournament.TournamentAdminService.ReasonBody;
import com.lftall.tournament.TournamentDtos.Created;
import com.lftall.tournament.TournamentDtos.MyTip;
import com.lftall.tournament.TournamentDtos.TipForm;
import com.lftall.tournament.TournamentTipService.AdminTip;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 대회 제보하기 (#150)
 * POST /api/tournaments/tips                     { sourceUrl, game?, memo? } → 201 { id } (로그인한 회원 누구나)
 * GET  /api/tournaments/tips/me                  → MyTip[] (내 제보 · 상태)
 * GET  /api/admin/tournament-tips?status=        → AdminTip[] (OPEN · USED · CLOSED, 최대 200)
 * POST /api/admin/tournament-tips/{id}/close     { reason } → 204 (열린 제보만, 제보자 알림)
 * 제보로 글 쓰기는 POST /api/tournaments 에 tipId (관리자만)
 */
@RestController
public class TournamentTipController {

	private final TournamentTipService tips;
	private final AdminService admins;

	public TournamentTipController(TournamentTipService tips, AdminService admins) {
		this.tips = tips;
		this.admins = admins;
	}

	@PostMapping("/api/tournaments/tips")
	@ResponseStatus(HttpStatus.CREATED)
	public Created create(@AuthenticationPrincipal AuthSession me, @RequestBody TipForm form) {
		return tips.create(me, form);
	}

	@GetMapping("/api/tournaments/tips/me")
	public List<MyTip> mine(@AuthenticationPrincipal AuthSession me) {
		return tips.mine(me);
	}

	@GetMapping("/api/admin/tournament-tips")
	public List<AdminTip> list(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return tips.list(status);
	}

	@PostMapping("/api/admin/tournament-tips/{id}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void close(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ReasonBody body, HttpServletRequest req) {
		tips.close(admins.current(me), Ids.uuid(id), body, req.getRemoteAddr());
	}

}
