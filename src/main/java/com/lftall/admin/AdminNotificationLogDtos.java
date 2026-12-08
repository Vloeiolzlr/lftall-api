package com.lftall.admin;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 관리자 알림 발송 기록 (#179) — 프론트 src/lib/admin-notification-logs.ts 의 AdminNotificationLog · AdminDelivery.
 * 사이트 알림 한 건 = 한 줄, 그 알림의 DM · 이메일 결과를 함께. 시각은 UTC ISO 8601, 이유 · 결과는 코드
 */
public final class AdminNotificationLogDtos {

	private AdminNotificationLogDtos() {
	}

	/** 받은 회원. memberId = users.id (회원 관리의 memberId), name = 구단 이름 · 선수 닉네임 · 표시 이름 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record LogMember(String memberId, String role, String name, String email) {
	}

	/**
	 * DM 또는 이메일 한 채널의 결과.
	 * status = PENDING(보내는 중 · 다시 시도 대기) · SENT · FAILED · SKIPPED(안 보냄)
	 * reason = 안 보낸 이유 SWITCH_OFF · NO_DISCORD · INACTIVE · NO_EMAIL (SKIPPED 일 때만)
	 * error = 실패 원문 (FAILED, 또는 다시 시도 대기 중인 PENDING), attempts = 시도 횟수,
	 * to = 이메일 받는 곳 (이메일만)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminDelivery(String status, String reason, String error, int attempts, Instant sentAt, String to) {
	}

	/**
	 * 한 줄 (GET /api/admin/notification-logs · /members/{id}/notification-logs · /applications/{id}/notification-logs).
	 * kind = APPLY · RESULT · WAR · POSTING · NOTICE · REPORT, read = 사이트에서 읽음.
	 * dm · email 이 없으면 그 채널 대상이 아닌 알림 (예: 그 역할엔 스위치가 없는 종류, V45 전에 안 보낸 것)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminNotificationLog(
			String notificationId,
			Instant at,
			LogMember member,
			String kind,
			String title,
			String href,
			boolean read,
			AdminDelivery dm,
			AdminDelivery email) {
	}

}
