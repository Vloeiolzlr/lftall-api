package com.lftall.admin;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.account.WithdrawService;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.MemberDtos.Member;
import com.lftall.admin.MemberDtos.MemberAlert;
import com.lftall.admin.MemberDtos.MemberHistory;
import com.lftall.admin.MemberDtos.Suspend;
import com.lftall.admin.MemberDtos.SuspendBody;
import com.lftall.admin.MemberDtos.WarnBody;
import com.lftall.admin.MemberRepository.Row;
import com.lftall.admin.MemberRepository.Sanction;
import com.lftall.admin.MemberRepository.Target;
import com.lftall.auth.User;
import com.lftall.common.error.ApiException;
import com.lftall.notification.NotificationDtos.AlertPref;
import com.lftall.notification.NotificationService;
import com.lftall.report.ReportRepository;
import com.lftall.report.SanctionType;

/**
 * 회원 관리 (2026-10-13 결정, #45). SUPER · OPERATOR 둘 다, 영구 정지 · 영구 정지 바꾸기 / 해제 · 탈퇴는 SUPER 만 (403 SUPER_ONLY)
 * - 목록: ?q= 이름 · 이메일, ?role=PLAYER|ORG|HOST, ?status=ACTIVE|SUSPENDED|WITHDRAWING|EXPIRING. 관리자 계정 빼고 최근 가입순 200명
 * - 경고: +1, 3 · 6 · 9 … 회째에 자동 7일 정지 (6-3 신고와 같은 규칙, 이미 더 길게 정지 중이면 긴 쪽)
 * - 정지: 이미 정지 중이어도 새 기간으로 바꿈 (지금부터). 정지 해제: 정지 중 아니면 409 NOT_SUSPENDED
 * - 탈퇴: 본인 탈퇴와 같은 정리 (WithdrawService, 클랜장도 막지 않음) → 30일 뒤 개인정보 삭제 (6-9). 탈퇴 대기 회원은 경고 · 정지 · 해제 409
 * - 회원 알림 (NOTICE, 스위치 무시 DM + 이메일) + 처리 기록 (바로가기 members)
 * - 기간 끝난 정지는 MemberJob 이 5분마다 풀어 줌 (이력 "정지 해제 · 기간 만료", 처리 기록 없음)
 */
@Service
public class MemberService {

	static final int LIST_LIMIT = 200;
	static final int AUTO_SUSPEND_EVERY = ReportReviewService.AUTO_SUSPEND_EVERY;
	static final String AUTO_SUSPEND_DAYS = ReportReviewService.AUTO_SUSPEND_DAYS;
	static final String EXPIRED = "기간 만료";
	/** "오늘 끝나는 정지"의 오늘 — 운영팀 기준 한국 날짜 */
	static final ZoneId OFFICE = ZoneId.of("Asia/Seoul");

	private final MemberRepository repo;
	private final ReportRepository sanctions;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final WithdrawService withdrawals;
	private final NotificationService notifications;

	public MemberService(MemberRepository repo, ReportRepository sanctions, AuditLog audit,
			ApplicationEventPublisher events,
			WithdrawService withdrawals, NotificationService notifications) {
		this.repo = repo;
		this.sanctions = sanctions;
		this.audit = audit;
		this.events = events;
		this.withdrawals = withdrawals;
		this.notifications = notifications;
	}

	@Transactional(readOnly = true)
	public List<Member> list(String q, String role, String status) {
		String query = q == null || q.isBlank() ? null : q.strip();
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		String r = upper(role);
		if (r != null && !List.of("PLAYER", "ORG", "HOST").contains(r)) {
			throw invalid("role 은 PLAYER · ORG · HOST 중 하나입니다");
		}
		String s = upper(status);
		if (s != null && !List.of("ACTIVE", "SUSPENDED", "WITHDRAWING", "EXPIRING").contains(s)) {
			throw invalid("status 는 ACTIVE · SUSPENDED · WITHDRAWING · EXPIRING 중 하나입니다");
		}
		Instant dayEnd = dayEnd();
		List<Row> rows = repo.list(query, r, s, dayEnd, LIST_LIMIT);
		Map<UUID, List<Sanction>> history = repo.sanctions(rows.stream().map(Row::id).toList()).stream()
				.collect(Collectors.groupingBy(Sanction::userId));
		// 알림 스위치 — 회원 설정 화면과 같은 값 (기본값 + 바꾼 값, #106)
		Map<UUID, Map<String, AlertPref>> alerts = notifications.alerts(rows.stream()
				.collect(Collectors.toMap(Row::id, Row::role, (a, b) -> a, java.util.LinkedHashMap::new)));
		var out = new ArrayList<Member>();
		for (Row m : rows) {
			List<Sanction> h = history.getOrDefault(m.id(), List.of());
			String profileId = m.profileId() == null ? null : m.profileId().toString();
			out.add(new Member(m.id().toString(), profileId, m.name(), m.role().name(), m.email(), m.status().name(), m.joinedAt(),
					m.lastSeenAt(), m.loginMethod(), m.discord(), m.verified(), m.postings(), m.applies(),
					m.reportsReceived(), m.warns(), suspend(m, h, dayEnd), m.withdrawRequestedAt(),
					h.stream().map(MemberService::history).toList(),
					alerts.getOrDefault(m.id(), Map.of()).entrySet().stream()
						.map(e -> new MemberAlert(e.getKey(), e.getValue().email(), e.getValue().dm())).toList()));
		}
		return out;
	}

	@Transactional
	public void warn(Admin admin, UUID id, WarnBody body, String ip) {
		Target t = target(id);
		String reason = body.reason().strip();
		String memo = memo(body.memo());
		int warns = sanctions.warn(t.id());
		sanctions.sanction(t.id(), SanctionType.WARN, null, null, reason, body.message().strip(), memo, admin.id(), null);
		audit.write(admin, new Entry("경고", Category.SANCTION, Tone.suspend, "USER", t.id().toString(),
				label(t), note(reason, memo), "members"), ip);
		events.publishEvent(new AdminEvents.MemberSanctioned(t.id(), null, body.message().strip(), admin.userId()));
		if (warns % AUTO_SUSPEND_EVERY == 0) {
			Instant until = sanctions.suspend(t.id(), AUTO_SUSPEND_DAYS);
			String note = "경고 " + warns + "회 누적";
			sanctions.sanction(t.id(), SanctionType.SUSPEND, AUTO_SUSPEND_DAYS, until, note, null, null, null, null);
			audit.write(null, new Entry("정지 " + AUTO_SUSPEND_DAYS + "일", Category.SANCTION, Tone.suspend, "USER",
					t.id().toString(), label(t), note, "members"), ip);
			events.publishEvent(new AdminEvents.MemberAutoSuspended(t.id(), warns, AUTO_SUSPEND_DAYS));
		}
	}

	@Transactional
	public void suspend(Admin admin, UUID id, SuspendBody body, String ip) {
		String days = body.days().strip().toUpperCase(Locale.ROOT);
		if (!List.of("3", "7", "30", "PERM").contains(days)) {
			throw invalid("정지 기간은 3 · 7 · 30 · PERM 중 하나입니다");
		}
		boolean perm = "PERM".equals(days);
		if (perm) {
			superOnly(admin, "영구 정지는 최고관리자만 할 수 있습니다");
		}
		Target t = target(id);
		if (t.status() == User.Status.SUSPENDED && t.suspendPerm()) {
			superOnly(admin, "영구 정지 중인 회원은 최고관리자만 바꿀 수 있습니다");
		}
		String reason = body.reason().strip();
		String memo = memo(body.memo());
		Instant until = perm ? null : Instant.now().plusSeconds(Long.parseLong(days) * 86_400);
		repo.suspend(t.id(), until);
		sanctions.sanction(t.id(), SanctionType.SUSPEND, days, until, reason, body.message().strip(), memo, admin.id(), null);
		audit.write(admin, new Entry(action(SanctionType.SUSPEND, days), perm ? Category.IRREVERSIBLE : Category.SANCTION,
				Tone.suspend, "USER", t.id().toString(), label(t), note(reason, memo), "members"), ip);
		events.publishEvent(new AdminEvents.MemberSanctioned(t.id(), days, body.message().strip(), admin.userId()));
	}

	@Transactional
	public void unsuspend(Admin admin, UUID id, String memo, String ip) {
		Target t = target(id);
		if (t.status() != User.Status.SUSPENDED) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_SUSPENDED", "정지 중인 회원이 아닙니다");
		}
		if (t.suspendPerm()) {
			superOnly(admin, "영구 정지 해제는 최고관리자만 할 수 있습니다");
		}
		String note = memo(memo);
		repo.unsuspend(t.id());
		sanctions.sanction(t.id(), SanctionType.UNSUSPEND, null, null, null, null, note, admin.id(), null);
		audit.write(admin, new Entry("정지 해제", Category.SANCTION, Tone.approve, "USER", t.id().toString(), label(t),
				note, "members"), ip);
		events.publishEvent(new AdminEvents.MemberReleased(t.id(), admin.userId()));
	}

	@Transactional
	public void withdraw(Admin admin, UUID id, String memo, String ip) {
		superOnly(admin, "회원 탈퇴는 최고관리자만 할 수 있습니다");
		Target t = repo.lock(id).orElseThrow(ApiException::notFound);
		if (t.status() == User.Status.WITHDRAWING) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_WITHDRAWING", "이미 탈퇴 처리 중인 회원입니다");
		}
		String note = memo(memo);
		withdrawals.begin(t.id());
		sanctions.sanction(t.id(), SanctionType.WITHDRAW, null, null, null, null, note, admin.id(), null);
		audit.write(admin, new Entry("탈퇴 처리", Category.IRREVERSIBLE, Tone.reject, "USER", t.id().toString(),
				label(t), note, "members"), ip);
		events.publishEvent(new AdminEvents.MemberWithdrawn(t.id(), admin.userId()));
	}

	/** MemberJob — 기간 끝난 정지를 풀고 회원마다 이력 한 줄 + 알림. 푼 회원 수 */
	@Transactional
	public int releaseExpired() {
		List<UUID> released = repo.releaseExpired();
		for (UUID id : released) {
			sanctions.sanction(id, SanctionType.UNSUSPEND, null, null, EXPIRED, null, null, null, null);
			events.publishEvent(new AdminEvents.MemberReleased(id, null));
		}
		return released.size();
	}

	// ─────────── 응답 모양 ───────────

	/** 정지 중이면 마지막 정지 이력으로 기간 · 사유 · 처리자 (실제 끝나는 시각은 users 기준) */
	private static Suspend suspend(Row m, List<Sanction> history, Instant dayEnd) {
		if (m.status() != User.Status.SUSPENDED) {
			return null;
		}
		Sanction last = history.stream().filter(s -> s.type() == SanctionType.SUSPEND).findFirst().orElse(null);
		String days = m.suspendPerm() ? "PERM" : last == null ? null : last.days();
		Instant until = m.suspendPerm() ? null : m.suspendedUntil();
		Boolean today = until != null && until.isBefore(dayEnd) ? Boolean.TRUE : null;
		return new Suspend(days, until, last == null || last.reason() == null ? "" : last.reason(),
				last == null ? "자동" : by(last), today);
	}

	private static MemberHistory history(Sanction s) {
		String tone = switch (s.type()) {
			case WARN -> "warn";
			case SUSPEND -> "suspend";
			case UNSUSPEND -> "release";
			default -> "neutral";
		};
		return new MemberHistory(s.at(), action(s.type(), s.days()), tone, note(s.reason(), s.memo()), by(s));
	}

	/** "경고" · "정지 7일" · "영구 정지" · "정지 해제" · "탈퇴 처리" */
	private static String action(SanctionType type, String days) {
		return switch (type) {
			case WARN -> "경고";
			case SUSPEND -> "PERM".equals(days) ? "영구 정지" : "정지 " + days + "일";
			case UNSUSPEND -> "정지 해제";
			default -> "탈퇴 처리";
		};
	}

	/** 처리자 — 관리자 없이 남은 탈퇴는 본인 탈퇴 (6-9) */
	private static String by(Sanction s) {
		if (s.adminName() == null) {
			return s.type() == SanctionType.WITHDRAW ? "본인" : "자동";
		}
		return Admin.actorName(s.adminLevel(), s.adminName());
	}

	/** "사유 — 메모" (둘 중 있는 것만) */
	private static String note(String reason, String memo) {
		if (reason == null) {
			return memo == null ? "" : memo;
		}
		return memo == null ? reason : reason + " — " + memo;
	}

	/** 처리 기록 대상 — "회원 · boost_master" */
	private static String label(Target t) {
		return "회원 · " + t.name();
	}

	/** 오늘(한국 날짜)이 끝나는 시각 */
	private static Instant dayEnd() {
		return LocalDate.now(OFFICE).plusDays(1).atStartOfDay(OFFICE).toInstant();
	}

	/** 경고 · 정지 · 해제할 회원. 없음 · 관리자 404, 탈퇴 대기 409 */
	private Target target(UUID id) {
		Target t = repo.lock(id).orElseThrow(ApiException::notFound);
		if (t.status() == User.Status.WITHDRAWING) {
			throw new ApiException(HttpStatus.CONFLICT, "MEMBER_WITHDRAWING", "탈퇴 처리 중인 회원입니다");
		}
		return t;
	}

	private static void superOnly(Admin admin, String message) {
		if (!admin.isSuper()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "SUPER_ONLY", message);
		}
	}

	private static String upper(String v) {
		return v == null || v.isBlank() ? null : v.strip().toUpperCase(Locale.ROOT);
	}

	private static String memo(String memo) {
		return memo == null || memo.isBlank() ? null : memo.strip();
	}

}
