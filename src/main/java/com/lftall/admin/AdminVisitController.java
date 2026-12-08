package com.lftall.admin;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.site.VisitFlowService;
import com.lftall.site.VisitFlowService.VisitFlow;

/**
 * GET /api/admin/visits/flow?from=2026-12-01&to=2026-12-07&loggedIn=false&locale=ko (#173) — 모든 관리자.
 * 날짜는 한국 날짜 (대시보드와 같음), 없으면 최근 7일. 비관리자는 404 (SecurityConfig)
 */
@RestController
@RequestMapping("/api/admin/visits")
public class AdminVisitController {

	private final AdminService admins;
	private final VisitFlowService flow;

	public AdminVisitController(AdminService admins, VisitFlowService flow) {
		this.admins = admins;
		this.flow = flow;
	}

	@GetMapping("/flow")
	public VisitFlow flow(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
			@RequestParam(required = false) Boolean loggedIn,
			@RequestParam(required = false) String locale) {
		admins.current(me);
		return flow.flow(from, to, loggedIn, locale);
	}

}
