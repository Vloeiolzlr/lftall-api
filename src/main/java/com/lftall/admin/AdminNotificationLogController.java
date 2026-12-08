package com.lftall.admin;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminNotificationLogDtos.AdminNotificationLog;
import com.lftall.auth.SessionService.AuthSession;

/**
 * 관리자 알림 발송 기록 (#179) — 모든 관리자. 비관리자는 404 (SecurityConfig + admins.current)
 * GET /api/admin/notification-logs?q=&kind=&channel=&result=  → AdminNotificationLog[] (최근 90일, 200건)
 * GET /api/admin/members/{id}/notification-logs               → AdminNotificationLog[] (그 회원이 받은 알림)
 * GET /api/admin/applications/{id}/notification-logs          → AdminNotificationLog[] (그 지원으로 구단에 간 알림)
 */
@RestController
@RequestMapping("/api/admin")
public class AdminNotificationLogController {

	private final AdminService admins;
	private final AdminNotificationLogService logs;

	public AdminNotificationLogController(AdminService admins, AdminNotificationLogService logs) {
		this.admins = admins;
		this.logs = logs;
	}

	@GetMapping("/notification-logs")
	public List<AdminNotificationLog> search(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String q, @RequestParam(required = false) String kind,
			@RequestParam(required = false) String channel, @RequestParam(required = false) String result) {
		admins.current(me);
		return logs.search(q, kind, channel, result);
	}

	@GetMapping("/members/{id}/notification-logs")
	public List<AdminNotificationLog> byMember(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return logs.byMember(id);
	}

	@GetMapping("/applications/{id}/notification-logs")
	public List<AdminNotificationLog> byApplication(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return logs.byApplication(id);
	}

}
