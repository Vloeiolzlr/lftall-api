package com.lftall.admin;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminNotificationLogDtos.AdminNotificationLog;
import com.lftall.admin.AdminNotificationLogRepository.Filter;
import com.lftall.common.error.ApiException;

/**
 * 관리자 알림 발송 기록 (2026-12-09 결정, #179) — 모든 관리자 (SUPER · OPERATOR)
 * - 전체 (최근 90일, ?q= ?kind= ?channel= ?result=) · 회원별 · 지원서별(구단에 간 새 지원자 알림), 최근 알림순 200건
 * - 받은 이메일 주소 · 실패 원문 · 시도 횟수까지 보여 줌, 알림 본문은 안 보여 줌
 * - 열람은 처리 기록에 안 남김. 다시 보내기 없음 (자동 재시도 1분 · 5분 · 30분은 DeliveryService)
 */
@Service
public class AdminNotificationLogService {

	private static final Set<String> KINDS = Set.of("APPLY", "RESULT", "WAR", "POSTING", "NOTICE", "REPORT");
	private static final Set<String> CHANNELS = Set.of("DM", "EMAIL");
	private static final Set<String> RESULTS = Set.of("PENDING", "SENT", "FAILED", "SKIPPED");

	private final AdminNotificationLogRepository repo;

	public AdminNotificationLogService(AdminNotificationLogRepository repo) {
		this.repo = repo;
	}

	/** GET /api/admin/notification-logs — 틀린 값 400 VALIDATION_FAILED */
	@Transactional(readOnly = true)
	public List<AdminNotificationLog> search(String q, String kind, String channel, String result) {
		String query = blank(q) ? null : q.strip();
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		return repo.search(new Filter(query, pick("kind", kind, KINDS), pick("channel", channel, CHANNELS),
				pick("result", result, RESULTS)));
	}

	/** GET /api/admin/members/{id}/notification-logs — 없는 회원 404 */
	@Transactional(readOnly = true)
	public List<AdminNotificationLog> byMember(String memberId) {
		UUID id = uuid(memberId);
		if (!repo.memberExists(id)) {
			throw ApiException.notFound();
		}
		return repo.byMember(id);
	}

	/** GET /api/admin/applications/{id}/notification-logs — 없는 지원 404. 대신 올린 공고 등 알림이 없으면 [] */
	@Transactional(readOnly = true)
	public List<AdminNotificationLog> byApplication(String applicationId) {
		UUID id = uuid(applicationId);
		if (!repo.applicationExists(id)) {
			throw ApiException.notFound();
		}
		return repo.byApplication(id);
	}

	private static String pick(String name, String value, Set<String> allowed) {
		if (blank(value)) {
			return null;
		}
		if (!allowed.contains(value)) {
			throw invalid(name + " 는 " + String.join(" · ", allowed.stream().sorted().toList()) + " 중 하나입니다");
		}
		return value;
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException | NullPointerException e) {
			throw ApiException.notFound();
		}
	}

}
