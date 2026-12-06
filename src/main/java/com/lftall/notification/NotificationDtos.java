package com.lftall.notification;

import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 알림 · 알림 스위치 응답 — 프론트 src/lib/notifications.ts · settings.ts 와 같은 이름.
 * 2026-10-12 결정(#33): loginMethod 에 이메일 가입자용 "EMAIL" 이 더 있음 (프론트 타입은 7단계에서)
 */
public final class NotificationDtos {

	private NotificationDtos() {
	}

	/** 종류 — 알림 스위치 id 와 같음 */
	public static final String APPLY = "APPLY";
	public static final String RESULT = "RESULT";
	public static final String WAR = "WAR";
	public static final String POSTING = "POSTING";
	public static final String NOTICE = "NOTICE";
	public static final String REPORT = "REPORT";

	/**
	 * 알림 하나 = AppNotification. at 은 만든 시각 (UTC ISO), unread = 아직 안 읽음.
	 * dm = 같은 문구로 디스코드 DM 도 보냈는지 (DM 발송은 5-2 단계라 지금은 늘 false)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AppNotification(String id, String kind, Instant at, String title, String body, String href,
			String cta, boolean dm, boolean unread) {
	}

	/** GET /api/me/settings = AccountSettings. role 은 PLAYER · ORG, loginMethod 는 EMAIL · GOOGLE · DISCORD */
	public record AccountSettings(String role, String loginMethod, String email, String roleLabel,
			DiscordLink discord, Map<String, AlertPref> alerts, String locale) {
	}

	/** 디스코드 연결 — 연결 안 됐으면 { connected: false } 만. connectedAt 은 그 회원 시간대 날짜 YYYY-MM-DD */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record DiscordLink(boolean connected, String displayName, String handle, String connectedAt) {
	}

	/** 종류별 스위치 (사이트 알림은 스위치와 상관없이 늘 쌓임) */
	public record AlertPref(boolean email, boolean dm) {
	}

	/** PATCH /api/me/settings/locale 요청 (#161) — 알림 · DM · 메일 언어 ko · en */
	public record LocaleForm(String locale) {
	}

	/** PATCH /api/me/settings/alerts 요청 — channel 은 email · dm */
	public record AlertForm(String alertId, String channel, Boolean on) {
	}

}
