package com.lftall.admin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.PostingAdminDtos.AdminPosting;
import com.lftall.admin.PostingAdminDtos.CloseBody;
import com.lftall.admin.PostingAdminDtos.Hidden;
import com.lftall.admin.PostingAdminDtos.HideBody;
import com.lftall.admin.PostingAdminDtos.PostingHistory;
import com.lftall.admin.PostingAdminRepository.History;
import com.lftall.admin.PostingAdminRepository.Row;
import com.lftall.admin.PostingAdminRepository.Target;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.posting.PostingDtos.PostingSection;
import com.lftall.report.ReportRepository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 공고 관리 (2026-10-13 결정, #47). 숨기기 · 해제 · 마감은 SUPER · OPERATOR, 삭제는 SUPER 만 (403 SUPER_ONLY)
 * - 목록: 숨김 · 마감 포함, 최근 등록순 200건 + 미처리 신고 공고. ?q= 제목 · 구단 이름, ?level=, ?status=OPEN|CLOSED|HIDDEN
 *   이력 · 숨긴 관리자는 처리 기록(audit_log)에서 읽음 (6-3 신고 처리로 숨긴 것 포함)
 * - 숨기기: 이미 숨김 409 ALREADY_HIDDEN. resolveReports 면 미처리 신고 묶음을 HIDE 로 닫고 신고자에게 결과 알림
 * - 해제: 숨김만 풂 (status 그대로 = 숨기기 전 상태), 숨김 아니면 409 NOT_HIDDEN
 * - 마감: 이미 마감 409 ALREADY_CLOSED, 숨긴 공고도 됨. 구단은 다시 열 수 있음
 * - 삭제: 사유 필수, 공고 + 지원 삭제, 미처리 신고 묶음은 HIDE 로 닫음. 처리 기록엔 제목 · 사유만
 * - 구단 알림 (NOTICE, 스위치 무시 사이트 + DM + 이메일, 지원자에겐 없음) + 처리 기록 (바로가기 postings)
 * - 운영자가 대신 올린 공고(#110)도 같은 처리, 목록에 managed 표시. 구단 계정이 없어서 알림은 안 감
 */
@Service
public class PostingAdminService {

	static final int LIST_LIMIT = 200;

	private static final TypeReference<List<PostingSection>> SECTIONS = new TypeReference<>() {
	};

	private final PostingAdminRepository repo;
	private final ReportRepository reports;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;

	public PostingAdminService(PostingAdminRepository repo, ReportRepository reports, AuditLog audit,
			ApplicationEventPublisher events, JsonMapper json) {
		this.repo = repo;
		this.reports = reports;
		this.audit = audit;
		this.events = events;
		this.json = json;
	}

	@Transactional(readOnly = true)
	public List<AdminPosting> list(String q, String level, String status) {
		String query = q == null || q.isBlank() ? null : q.strip();
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		String l = upper(level);
		if (l != null && !List.of("PRO", "AMATEUR").contains(l)) {
			throw invalid("level 은 PRO · AMATEUR 중 하나입니다");
		}
		String s = upper(status);
		if (s != null && !List.of("OPEN", "CLOSED", "HIDDEN").contains(s)) {
			throw invalid("status 는 OPEN · CLOSED · HIDDEN 중 하나입니다");
		}
		List<Row> rows = repo.list(query, l, s, LIST_LIMIT);
		Map<UUID, List<History>> history = repo.history(rows.stream().map(Row::id).toList()).stream()
				.collect(Collectors.groupingBy(History::postingId));
		return rows.stream().map(r -> map(r, history.getOrDefault(r.id(), List.of())))
				.sorted(Comparator.comparingLong(AdminPosting::openReports).reversed()
						.thenComparing(AdminPosting::createdAt, Comparator.reverseOrder()))
				.toList();
	}

	@Transactional
	public void hide(Admin admin, UUID id, HideBody body, String ip) {
		Target t = lock(id);
		if (t.hidden()) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_HIDDEN", "이미 숨긴 공고입니다");
		}
		String reason = body.reason().strip();
		String message = body.message().strip();
		String memo = memo(body.memo());
		repo.hide(t.id(), reason);

		String resolved = null;
		if (body.resolveReports()) {
			UUID caseId = repo.openCase(t.id()).orElse(null);
			if (caseId != null) {
				List<UUID> reporters = reports.reporters(caseId);
				reports.close(caseId, "HIDE", null, message, admin.id(), join(reason, memo));
				events.publishEvent(new AdminEvents.ReportDecided(reporters, t.title(), true, admin.userId()));
				resolved = "신고 " + reporters.size() + "건 함께 처리";
			}
		}
		audit.write(admin, entry("숨김", Category.CONTENT, Tone.hide, t, join(reason, resolved, memo)), ip);
		events.publishEvent(new AdminEvents.PostingModerated(
				t.ownerUserId(), t.id(), t.title(), true, message, admin.userId()));
	}

	@Transactional
	public void unhide(Admin admin, UUID id, String memo, String ip) {
		Target t = lock(id);
		if (!t.hidden()) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_HIDDEN", "숨긴 공고가 아닙니다");
		}
		repo.unhide(t.id());
		audit.write(admin, entry("숨김 해제", Category.CONTENT, Tone.approve, t, memo(memo)), ip);
		events.publishEvent(new AdminEvents.PostingUnhidden(t.ownerUserId(), t.id(), t.title(), admin.userId()));
	}

	@Transactional
	public void close(Admin admin, UUID id, CloseBody body, String ip) {
		Target t = lock(id);
		if ("CLOSED".equals(t.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLOSED", "이미 마감된 공고입니다");
		}
		String message = body.message().strip();
		repo.close(t.id());
		audit.write(admin, entry("강제 마감", Category.CONTENT, Tone.reject, t, memo(body.memo())), ip);
		events.publishEvent(new AdminEvents.PostingModerated(
				t.ownerUserId(), t.id(), t.title(), false, message, admin.userId()));
	}

	@Transactional
	public void delete(Admin admin, UUID id, String memo, String ip) {
		if (!admin.isSuper()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "SUPER_ONLY", "공고 삭제는 최고관리자만 할 수 있습니다");
		}
		Target t = lock(id);
		String reason = memo.strip();
		UUID caseId = repo.openCase(t.id()).orElse(null);
		if (caseId != null) {
			List<UUID> reporters = reports.reporters(caseId);
			reports.close(caseId, "HIDE", null, null, admin.id(), "공고 삭제 · " + reason);
			events.publishEvent(new AdminEvents.ReportDecided(reporters, t.title(), true, admin.userId()));
		}
		repo.delete(t.id());
		audit.write(admin, entry("삭제", Category.IRREVERSIBLE, Tone.reject, t, reason), ip);
		events.publishEvent(new AdminEvents.PostingDeleted(t.ownerUserId(), t.title(), admin.userId()));
	}

	private Target lock(UUID id) {
		return repo.lock(id).orElseThrow(ApiException::notFound);
	}

	// ─────────── 응답 모양 ───────────

	private AdminPosting map(Row r, List<History> history) {
		boolean hidden = r.hiddenAt() != null;
		String hiddenBy = history.stream().filter(h -> "hide".equals(h.tone()) || "suspend".equals(h.tone()))
				.map(History::by).findFirst().orElse("운영팀");
		return new AdminPosting(r.id().toString(), r.title(), r.org(), r.verified(), r.level(),
				Game.valueOf(r.game()).label(), r.position(), Region.valueOf(r.region()).label(),
				hidden ? "HIDDEN" : r.status(), hidden ? r.status() : null, r.deadline(), r.createdAt(),
				r.overdue() ? true : null, r.views(), r.applies(), r.openReports(),
				r.caseId() == null ? null : r.caseId().toString(), r.reportReason(),
				hidden ? new Hidden(r.hiddenAt(), hiddenBy, r.hiddenReason()) : null, body(r.sectionsJson()),
				contact(r.contactDiscord(), r.contactEmail()),
				history.stream().map(h -> new PostingHistory(h.at(), h.action(), tone(h.tone()), h.note(), h.by()))
						.toList(),
				r.managed() ? true : null);
	}

	/** 처리 기록 색 → 이력 색: 숨김(신고 처리 제재 포함) hide, 해제 release, 마감 · 삭제 close */
	private static String tone(String auditTone) {
		return switch (auditTone) {
			case "hide", "suspend" -> "hide";
			case "approve" -> "release";
			default -> "close";
		};
	}

	/** 본문 글 블록 · 목록 항목을 이어 붙임 (이미지 블록은 뺌). 편집기 글은 태그를 뺀 보이는 글 (#136) */
	private String body(String sectionsJson) {
		var parts = new ArrayList<String>();
		for (PostingSection s : json.readValue(sectionsJson, SECTIONS)) {
			if (s.body() != null && !s.body().isBlank()) {
				parts.add(RichText.text(s.body()));
			}
			if (s.items() != null) {
				s.items().stream().filter(i -> i != null && !i.isBlank()).map(i -> "· " + i.strip()).forEach(parts::add);
			}
		}
		return String.join("\n", parts);
	}

	private static String contact(String discord, String email) {
		String c = join(discord == null ? null : "디스코드 " + discord, email == null ? null : "이메일 " + email);
		return c == null ? "" : c;
	}

	/** 처리 기록 대상 — "공고 · 대리 랭크 구합니다" */
	private static Entry entry(String action, Category category, Tone tone, Target t, String note) {
		return new Entry(action, category, tone, "POSTING", t.id().toString(), "공고 · " + t.title(), note, "postings");
	}

	/** null · 빈 값을 빼고 " · " 로 이음 (다 비면 null) */
	private static String join(String... parts) {
		String s = Stream.of(parts).filter(p -> p != null && !p.isBlank()).collect(Collectors.joining(" · "));
		return s.isEmpty() ? null : s;
	}

	private static String memo(String memo) {
		return memo == null || memo.isBlank() ? null : memo.strip();
	}

	private static String upper(String v) {
		return v == null || v.isBlank() ? null : v.strip().toUpperCase(Locale.ROOT);
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
