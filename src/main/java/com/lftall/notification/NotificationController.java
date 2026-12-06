package com.lftall.notification;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.notification.NotificationDtos.AccountSettings;
import com.lftall.notification.NotificationDtos.AlertForm;
import com.lftall.notification.NotificationDtos.LocaleForm;
import com.lftall.notification.NotificationDtos.AppNotification;

/**
 * 사이트 알림 · 알림 스위치 (#33) — 모두 로그인 필요
 * GET   /api/notifications?cursor=     → AppNotification[] (최신순 50개, 90일)
 * POST  /api/notifications/{id}/read   → 204
 * POST  /api/notifications/read-all    → 204
 * GET   /api/me/settings               → AccountSettings
 * PATCH /api/me/settings/alerts        → 204 ({ alertId, channel, on })
 */
@RestController
public class NotificationController {

	private final NotificationService notifications;

	public NotificationController(NotificationService notifications) {
		this.notifications = notifications;
	}

	// GET 은 SecurityConfig 에서 열려 있어서 여기서 로그인 확인
	@GetMapping("/api/notifications")
	@PreAuthorize("isAuthenticated()")
	public List<AppNotification> list(@RequestParam(required = false) String cursor,
			@AuthenticationPrincipal AuthSession me) {
		return notifications.list(me, cursor);
	}

	@PostMapping("/api/notifications/{id}/read")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void read(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		notifications.read(id, me);
	}

	@PostMapping("/api/notifications/read-all")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void readAll(@AuthenticationPrincipal AuthSession me) {
		notifications.readAll(me);
	}

	@GetMapping("/api/me/settings")
	@PreAuthorize("isAuthenticated()")
	public AccountSettings settings(@AuthenticationPrincipal AuthSession me) {
		return notifications.settings(me);
	}

	/** 알림 · DM · 메일 언어 (#161) — 로그인한 채 언어 버튼을 누르거나 설정에서 바꿀 때 */
	@PatchMapping("/api/me/settings/locale")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void updateLocale(@RequestBody(required = false) LocaleForm form, @AuthenticationPrincipal AuthSession me) {
		notifications.updateLocale(me, form);
	}

	@PatchMapping("/api/me/settings/alerts")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void updateAlert(@RequestBody(required = false) AlertForm form, @AuthenticationPrincipal AuthSession me) {
		notifications.updateAlert(me, form);
	}

}
