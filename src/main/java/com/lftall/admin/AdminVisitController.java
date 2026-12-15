package com.lftall.admin;

import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.site.AdminIps;
import com.lftall.site.AdminIps.AdminIp;
import com.lftall.site.VisitFlowService;
import com.lftall.site.VisitFlowService.VisitFlow;

import jakarta.servlet.http.HttpServletRequest;

/**
 * GET /api/admin/visits/flow?from=2026-12-01&to=2026-12-07&loggedIn=false&locale=ko (#173) — 모든 관리자.
 * 날짜는 한국 날짜 (대시보드와 같음), 없으면 최근 7일. 비관리자는 404 (SecurityConfig)
 * 통계에서 빼는 관리자 IP (#195): GET /api/admin/visits/ips → AdminIp[], DELETE /api/admin/visits/ips?ip= → 204 (감사 기록)
 */
@RestController
@RequestMapping("/api/admin/visits")
public class AdminVisitController {

	private final AdminService admins;
	private final VisitFlowService flow;
	private final AdminIps adminIps;

	public AdminVisitController(AdminService admins, VisitFlowService flow, AdminIps adminIps) {
		this.admins = admins;
		this.flow = flow;
		this.adminIps = adminIps;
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

	/** 기억된 관리자 IP (최근 본 순) */
	@GetMapping("/ips")
	public List<AdminIp> ips(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return adminIps.list();
	}

	/** 기억된 IP 지우기. 없는 IP 면 404. 지금 쓰는 IP 를 지우면 다음 관리자 요청 때 다시 기억됨 */
	@DeleteMapping("/ips")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteIp(@AuthenticationPrincipal AuthSession me, @RequestParam String ip, HttpServletRequest req) {
		adminIps.delete(admins.current(me), ip, req.getRemoteAddr());
	}

}
