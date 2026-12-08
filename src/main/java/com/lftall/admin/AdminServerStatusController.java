package com.lftall.admin;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.ops.ServerStatusDtos.ServerStatus;
import com.lftall.ops.ServerStatusService;

/**
 * GET /api/admin/server-status?days=7 (#183) — 모든 관리자. days = 요청 그래프 기간 (1~30, 기본 7).
 * 비관리자는 404 (SecurityConfig)
 */
@RestController
@RequestMapping("/api/admin/server-status")
public class AdminServerStatusController {

	private final AdminService admins;
	private final ServerStatusService status;

	public AdminServerStatusController(AdminService admins, ServerStatusService status) {
		this.admins = admins;
		this.status = status;
	}

	@GetMapping
	public ServerStatus status(@AuthenticationPrincipal AuthSession me, @RequestParam(required = false) Integer days) {
		admins.current(me);
		return status.status(days);
	}

}
