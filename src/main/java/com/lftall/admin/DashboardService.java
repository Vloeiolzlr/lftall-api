package com.lftall.admin;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminAccountDtos.ActivePostings;
import com.lftall.admin.AdminAccountDtos.AdminCounts;
import com.lftall.admin.AdminAccountDtos.AdminDashboard;
import com.lftall.admin.AdminAccountDtos.RecentAudit;
import com.lftall.admin.AdminAccountDtos.ReportItem;
import com.lftall.admin.AdminAccountDtos.Todo;
import com.lftall.admin.AdminAccountDtos.VerifyItem;
import com.lftall.admin.AdminDtos.VerifyRequest;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.DashboardRepository.Series;
import com.lftall.admin.DashboardRepository.VerifyStat;
import com.lftall.common.ReviewStatus;
import com.lftall.report.ReportDtos.ReportCase;
import com.lftall.report.ReportDtos.ReportEntry;
import com.lftall.report.ReportStatus;

/**
 * 관리자 대시보드 (SUPER · OPERATOR, 2026-10-13 결정 #51). 타입 모양 그대로, 시간만 ISO.
 * - 하루 경계는 한국 시간 (운영팀 기준), today = "2026-10-05", series 30일 (마지막이 오늘)
 * - activePostings.deltaPct = 7일 전 같은 값 대비 % (7일 전이 0이면 0)
 * - 대기열 상위 3개 (구단 인증: 오래된 순 / 신고: 긴급 먼저 → 오래된 순), 최근 처리 기록 5개
 * - OPERATOR 는 최근 처리 기록에 본인 처리만 (전체 기록은 SUPER 만)
 * - series.visit = 하루 방문자 수 (같은 사람은 하루 1명, #98)
 */
@Service
public class DashboardService {

	static final int DAYS = 30;
	static final int QUEUE = 3;
	static final int RECENT = 5;
	static final ZoneId OFFICE = ZoneId.of("Asia/Seoul");

	private final DashboardRepository repo;
	private final VerifyService verifications;
	private final ReportReviewService reports;
	private final AuditService audit;

	public DashboardService(DashboardRepository repo, VerifyService verifications, ReportReviewService reports,
			AuditService audit) {
		this.repo = repo;
		this.verifications = verifications;
		this.reports = reports;
		this.audit = audit;
	}

	@Transactional(readOnly = true)
	public AdminDashboard dashboard(Admin me) {
		Instant now = Instant.now();
		LocalDate today = LocalDate.now(OFFICE);
		return new AdminDashboard(today.toString(), todos(now, today), series(today), activePostings(now),
				verifyQueue(me, today), reportQueue(), recent(me));
	}

	@Transactional(readOnly = true)
	public AdminCounts counts() {
		long[] c = repo.counts();
		return new AdminCounts(c[0], c[1], c[2], c[3], c[4]);
	}

	// ─────────── 할 일 ───────────

	private List<Todo> todos(Instant now, LocalDate today) {
		VerifyStat v = repo.verify(now.minus(Duration.ofDays(3)));
		String verifyNote = v.oldestAt() == null ? "대기 중인 신청이 없습니다"
				: "가장 오래된 신청 · " + LocalDate.ofInstant(v.oldestAt(), OFFICE);

		long[] r = repo.openReports();
		List<String> reasons = repo.topReasons(r[1] > 0, 2);
		String reportNote = reasons.isEmpty() ? "열린 신고가 없습니다" : String.join(" · ", reasons);

		long[] t = repo.tournaments();

		long ending = repo.suspensionsEndingBefore(today.plusDays(1).atStartOfDay(OFFICE).toInstant());
		return List.of(
				new Todo("verify", "구단 인증 심사", v.pending(), v.old() > 0 ? "3일 경과 " + v.old() : null, verifyNote,
						"심사하기"),
				new Todo("reports", "신고 처리", r[0], r[1] > 0 ? "긴급 " + r[1] : null, reportNote, "검토하기"),
				new Todo("members", "정지 만료 예정", ending, null,
						ending > 0 ? "오늘 안에 자동으로 풀립니다" : "오늘 끝나는 정지가 없습니다", "확인"),
				new Todo("tournaments", "대회 글 승인", t[0] + t[2], t[1] > 0 ? "수정됨 " + t[1] : null,
						t[2] > 0 ? "공유된 대회 " + t[2] + "건 포함 · 원문 링크를 열어 확인해 주세요"
								: t[0] + t[1] > 0 ? "원문 링크를 열어 확인해 주세요" : "대기 중인 대회 글이 없습니다",
						"확인하기"));
	}

	// ─────────── 일별 추이 · 모집 중 공고 ───────────

	private Map<String, List<Long>> series(LocalDate today) {
		LocalDate from = today.minusDays(DAYS - 1);
		var out = new LinkedHashMap<String, List<Long>>();
		out.put("signup", repo.daily(Series.SIGNUP, from, today, OFFICE.getId()));
		out.put("posting", repo.daily(Series.POSTING, from, today, OFFICE.getId()));
		out.put("apply", repo.daily(Series.APPLY, from, today, OFFICE.getId()));
		out.put("visit", repo.dailyVisitors(from, today));
		return out;
	}

	private ActivePostings activePostings(Instant now) {
		long value = repo.activePostingsNow();
		long before = repo.activePostingsAt(now.minus(Duration.ofDays(7)));
		long pct = before == 0 ? 0 : Math.round((value - before) * 100.0 / before);
		return new ActivePostings(value, pct);
	}

	// ─────────── 대기열 ───────────

	private List<VerifyItem> verifyQueue(Admin me, LocalDate today) {
		return verifications.list(me, ReviewStatus.PENDING.name()).stream()
				.sorted(Comparator.comparing(VerifyRequest::submittedAt))
				.limit(QUEUE)
				.map(v -> new VerifyItem(v.orgId(), v.initials(), v.orgName(), meta(v),
						ChronoUnit.DAYS.between(LocalDate.ofInstant(v.submittedAt(), OFFICE), today)))
				.toList();
	}

	/** "오버워치 2 · 아마추어 · 서류 2개" (게임이 없으면 뺌) */
	private static String meta(VerifyRequest v) {
		var parts = new ArrayList<String>();
		if (v.game() != null && !v.game().isBlank()) {
			parts.add(v.game());
		}
		parts.add(v.level());
		parts.add("서류 " + v.docs().size() + "개");
		return String.join(" · ", parts);
	}

	private List<ReportItem> reportQueue() {
		return reports.list(ReportStatus.OPEN.name()).stream()
				.sorted(Comparator.comparing(ReportCase::urgent).reversed().thenComparing(ReportCase::firstAt))
				.limit(QUEUE)
				.map(c -> new ReportItem(c.reportId(), c.kind(), topReason(c.reports()), c.urgent(),
						"신고 " + c.reports().size(), c.target(), c.firstAt()))
				.toList();
	}

	/** 묶음 안에서 가장 많이 나온 사유 (같으면 먼저 들어온 것) */
	private static String topReason(List<ReportEntry> entries) {
		Map<String, Long> n = entries.stream().sorted(Comparator.comparing(ReportEntry::at))
				.collect(Collectors.groupingBy(ReportEntry::reason, LinkedHashMap::new, Collectors.counting()));
		String best = "";
		long max = 0;
		for (var e : n.entrySet()) {
			if (e.getValue() > max) {
				best = e.getKey();
				max = e.getValue();
			}
		}
		return best;
	}

	// ─────────── 최근 처리 기록 ───────────

	private List<RecentAudit> recent(Admin me) {
		return audit.recent(me.isSuper() ? null : me.id(), RECENT).stream()
				.map(r -> new RecentAudit(r.id().toString(), r.at(), r.actor(), r.action(), r.tone(), r.target(),
						r.note()))
				.toList();
	}

}
