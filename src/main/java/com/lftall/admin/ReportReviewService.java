package com.lftall.admin;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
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

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.report.ReportDtos.OwnerStat;
import com.lftall.report.ReportDtos.ReportCase;
import com.lftall.report.ReportDtos.ReportEntry;
import com.lftall.report.ReportDtos.ResolveBody;
import com.lftall.report.ReportDtos.Snapshot;
import com.lftall.report.ReportRepository.CaseRow;
import com.lftall.report.ReportRepository.Sanctions;
import com.lftall.report.ReportRepository.Target;
import com.lftall.report.ReportRepository;
import com.lftall.report.ReportRules.Kind;
import com.lftall.report.ReportStatus;
import com.lftall.report.SanctionType;

import tools.jackson.databind.json.JsonMapper;

/**
 * 신고 처리 (2026-10-13 결정, #41). SUPER · OPERATOR 둘 다, 영구 정지만 SUPER (아니면 403 SUPER_ONLY)
 * - 목록: 미처리 전부 (긴급 → 신고 많은 순 → 오래된 순) + 처리 완료 최근 100건. ?status=OPEN|CLOSED
 * - 처리: 숨김 · 경고 · 정지 모두 대상을 숨김. 제재 받는 사람 = 공고 · 구단 → 구단 계정, 프로필 → 선수, 모집 글 → 클랜장
 *   경고는 3 · 6 · 9 … 회째에 자동 7일 정지 (경고 수는 안 줄임), 정지는 이미 더 길게 정지 중이면 긴 쪽 유지
 * - 주인: 관리자 안내문 그대로 (NOTICE, 스위치 무시 사이트 + DM + 이메일). 신고자: 결과만 (REPORT, 스위치대로)
 * - 처리 기록 남김 (바로가기 reports). 이미 처리된 묶음 → 409 ALREADY_DECIDED
 * - 운영자가 대신 만든 구단(#110)의 공고 · 구단 · 클랜(#112) · 선수(#126): 숨김만 (경고 · 정지는 409 NO_MEMBER_TO_SANCTION), 주인 알림 없음
 */
@Service
public class ReportReviewService {

	static final int CLOSED_LIMIT = 100;
	static final int AUTO_SUSPEND_EVERY = 3;
	static final String AUTO_SUSPEND_DAYS = "7";

	private final ReportRepository repo;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;

	public ReportReviewService(ReportRepository repo, AuditLog audit,
			ApplicationEventPublisher events, JsonMapper json) {
		this.repo = repo;
		this.audit = audit;
		this.events = events;
		this.json = json;
	}

	@Transactional(readOnly = true)
	public List<ReportCase> list(String status) {
		String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
		ReportStatus filter = Enums.of(ReportStatus.class, s);
		if (s != null && filter == null) {
			throw invalid("status 는 OPEN · CLOSED 중 하나입니다");
		}
		List<CaseRow> cases = repo.cases(filter, CLOSED_LIMIT);
		Map<UUID, List<ReportEntry>> entries = repo.entries(cases.stream().map(CaseRow::id).toList()).stream()
				.collect(Collectors.groupingBy(ReportRepository.Entry::caseId, Collectors.mapping(
						e -> new ReportEntry(e.by(), e.reason(), e.at(), e.text()), Collectors.toList())));
		var out = new ArrayList<ReportCase>();
		for (CaseRow c : cases) {
			Target t = repo.target(c.kind(), c.targetId()).orElse(null);
			out.add(map(c, t, entries.getOrDefault(c.id(), List.of())));
		}
		return out;
	}

	@Transactional
	public void resolve(Admin admin, UUID caseId, ResolveBody body, String ip) {
		String action = body.action().trim().toUpperCase(Locale.ROOT);
		if (!List.of("HIDE", "WARN", "SUSPEND").contains(action)) {
			throw invalid("action 은 HIDE · WARN · SUSPEND 중 하나입니다");
		}
		String days = null;
		if ("SUSPEND".equals(action)) {
			days = body.suspendDays() == null ? null : body.suspendDays().trim().toUpperCase(Locale.ROOT);
			if (days == null || !List.of("3", "7", "30", "PERM").contains(days)) {
				throw invalid("정지 기간은 3 · 7 · 30 · PERM 중 하나입니다");
			}
			if ("PERM".equals(days) && !admin.isSuper()) {
				throw new ApiException(HttpStatus.FORBIDDEN, "SUPER_ONLY", "영구 정지는 최고관리자만 할 수 있습니다");
			}
		}
		CaseRow c = open(caseId);
		Target t = repo.target(c.kind(), c.targetId()).orElseThrow(ApiException::notFound);
		if (t.ownerUserId() == null && !"HIDE".equals(action)) { // 대신 만든 구단 (#110) · 클랜 (#112) · 선수 (#126) — 제재할 회원이 없음
			throw new ApiException(HttpStatus.CONFLICT, "NO_MEMBER_TO_SANCTION",
					"운영자가 대신 올린 팀 · 선수라 경고 · 정지할 회원이 없습니다. 숨김으로 처리해 주세요");
		}
		String reason = repo.topReason(c.id());
		String message = body.ownerMessage().trim();
		String memo = memo(body.memo());

		repo.hide(c.kind(), c.targetId(), reason);
		if ("WARN".equals(action)) {
			int warns = repo.warn(t.ownerUserId());
			repo.sanction(t.ownerUserId(), SanctionType.WARN, null, null, reason, message, memo, admin.id(), c.id());
			if (warns % AUTO_SUSPEND_EVERY == 0) {
				Instant until = repo.suspend(t.ownerUserId(), AUTO_SUSPEND_DAYS);
				String note = "경고 " + warns + "회 누적";
				repo.sanction(t.ownerUserId(), SanctionType.SUSPEND, AUTO_SUSPEND_DAYS, until, note, null, null, null, c.id());
				audit.write(null, new Entry("정지 7일", Category.SANCTION, Tone.suspend, "USER",
						t.ownerUserId().toString(), "회원 · " + t.owner(), note, "members"), ip);
			}
		}
		else if ("SUSPEND".equals(action)) {
			Instant until = repo.suspend(t.ownerUserId(), days);
			repo.sanction(t.ownerUserId(), SanctionType.SUSPEND, days, until, reason, message, memo, admin.id(), c.id());
		}
		repo.close(c.id(), action, days, message, admin.id(), memo);

		boolean perm = "PERM".equals(days);
		String label = switch (action) {
			case "HIDE" -> "숨김";
			case "WARN" -> "숨김 + 경고";
			default -> perm ? "숨김 + 영구 정지" : "숨김 + 정지 " + days + "일";
		};
		Category category = "HIDE".equals(action) ? Category.CONTENT : perm ? Category.IRREVERSIBLE : Category.SANCTION;
		audit.write(admin, new Entry(label, category, "HIDE".equals(action) ? Tone.hide : Tone.suspend,
				c.kind().name(), c.targetId().toString(), targetLabel(c, t), note(reason, memo), "reports"), ip);

		events.publishEvent(new AdminEvents.ReportActionTaken(
				t.ownerUserId(), c.kind().href(c.targetId().toString()), t.label(), message,
				admin.userId()));
		events.publishEvent(new AdminEvents.ReportDecided(repo.reporters(c.id()), t.label(), true, admin.userId()));
	}

	@Transactional
	public void dismiss(Admin admin, UUID caseId, String memo, String ip) {
		CaseRow c = open(caseId);
		Target t = repo.target(c.kind(), c.targetId()).orElse(null);
		String note = memo(memo);
		repo.close(c.id(), "DISMISS", null, null, admin.id(), note);
		audit.write(admin, new Entry("기각", Category.CONTENT, Tone.reject, c.kind().name(), c.targetId().toString(),
				targetLabel(c, t), note, "reports"), ip);
		events.publishEvent(new AdminEvents.ReportDecided(
				repo.reporters(c.id()), t == null ? c.kind().label() : t.label(), false,
				admin.userId()));
	}

	private CaseRow open(UUID caseId) {
		CaseRow c = repo.lock(caseId).orElseThrow(ApiException::notFound);
		if (c.status() != ReportStatus.OPEN) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_DECIDED", "이미 처리된 신고입니다");
		}
		return c;
	}

	// ─────────── 응답 모양 ───────────

	private ReportCase map(CaseRow c, Target t, List<ReportEntry> reports) {
		Snapshot snapshot = json.readValue(c.snapshotJson(), Snapshot.class);
		String decidedBy = c.deciderName() == null ? null : Admin.actorName(c.deciderLevel(), c.deciderName());
		String id = c.targetId().toString();
		return new ReportCase(c.id().toString(), c.kind().label(), id, c.kind().href(id), c.urgent(), c.status().name(),
				t == null ? "(삭제된 대상)" : t.label(), t == null ? "" : t.owner(), t == null ? "" : t.ownerMeta(),
				c.firstAt(), snapshot, c.flagged(), reports, t == null ? List.of() : stats(c, t), c.action(),
				decidedBy, c.decidedAt(), c.decisionNote());
	}

	/** 가입(모집 글이면 클랜 창단) · 작성 공고(모집 글) N건 · 이전 경고 · 이전 정지 */
	private List<OwnerStat> stats(CaseRow c, Target t) {
		Sanctions s = t.ownerUserId() == null ? new Sanctions(0, 0) : repo.sanctions(t.ownerUserId());
		var out = new ArrayList<OwnerStat>();
		boolean recruit = c.kind() == Kind.RECRUIT;
		out.add(new OwnerStat(recruit ? "클랜 창단" : "가입", t.since().toString(), null));
		if (t.posts() != null) {
			out.add(new OwnerStat(recruit ? "모집 글" : "작성 공고", t.posts() + "건", null));
		}
		out.add(new OwnerStat("이전 경고", s.warns() == 0 ? "없음" : s.warns() + "회", s.warns() > 0 ? true : null));
		out.add(new OwnerStat("이전 정지", s.suspends() == 0 ? "없음" : s.suspends() + "회", null));
		return out;
	}

	/** 처리 기록 대상 — "공고 · 대리 랭크 구합니다" */
	private static String targetLabel(CaseRow c, Target t) {
		return c.kind().label() + " · " + (t == null ? c.targetId() : t.label());
	}

	private static String note(String reason, String memo) {
		return memo == null ? reason : reason + " · " + memo;
	}

	private static String memo(String memo) {
		return memo == null || memo.isBlank() ? null : memo.trim();
	}

}
