package com.lftall.admin;

import static com.lftall.common.error.ApiException.invalid;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.DisputeDtos.ClanWarDispute;
import com.lftall.admin.DisputeDtos.DecideBody;
import com.lftall.admin.DisputeDtos.DisputeSide;
import com.lftall.admin.DisputeRepository.DisputeRow;
import com.lftall.admin.DisputeRepository.Evidence;
import com.lftall.admin.DisputeRepository.Team;
import com.lftall.common.Codes.Game;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.war.DisputeKind;
import com.lftall.war.DisputeStatus;
import com.lftall.war.EvidenceKind;
import com.lftall.war.WarEvents;
import com.lftall.war.WarRules;
import com.lftall.war.WarResultService;
import com.lftall.war.WarState;

/**
 * 대전 분쟁 판정 (2026-10-13 결정, #43). SUPER · OPERATOR 둘 다
 * - 목록: 대기 전부 (오래된 순) + 완료 최근 100건. ?status=OPEN|DECIDED. 화면 a · b = 결과 불일치면 경기의 두 팀, 노쇼면 신고한 팀 · 신고당한 팀
 * - 판정: 대기 중이면 언제든 (노쇼 소명 24시간 안이라도). 이미 판정(자동 몰수 포함) → 409 ALREADY_DECIDED
 *   결과 불일치 A · B = 보통 확정 (스코어는 이긴 팀 기준, 비면 이긴 팀이 넣은 값, 그것도 없으면 400 SCORE_REQUIRED)
 *   노쇼 A · B = 이긴 쪽 몰수승 (선수 경기 수 안 셈), VOID = 경기 취소 (기록 · 레이팅 없음, 노쇼면 신고 기각)
 * - 양쪽 팀 알림 (WAR, 사유 포함) + 처리 기록 (REVIEW, 바로가기 없음 — audit_log.link 목록에 분쟁이 없음)
 */
@Service
public class DisputeReviewService {

	static final int DECIDED_LIMIT = 100;

	private final DisputeRepository repo;
	private final WarResultService wars;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;

	public DisputeReviewService(DisputeRepository repo, WarResultService wars, AuditLog audit,
			ApplicationEventPublisher events) {
		this.repo = repo;
		this.wars = wars;
		this.audit = audit;
		this.events = events;
	}

	@Transactional(readOnly = true)
	public List<ClanWarDispute> list(String status) {
		String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
		DisputeStatus filter = Enums.of(DisputeStatus.class, s);
		if (s != null && filter == null) {
			throw invalid("status 는 OPEN · DECIDED 중 하나입니다");
		}
		return repo.list(filter, DECIDED_LIMIT).stream().map(this::map).toList();
	}

	@Transactional
	public void decide(Admin admin, UUID id, DecideBody body, String ip) {
		String outcome = body.outcome().trim().toUpperCase(Locale.ROOT);
		if (!List.of("A", "B", "VOID").contains(outcome)) {
			throw invalid("outcome 은 A · B · VOID 중 하나입니다");
		}
		String reason = body.reason().strip();
		if (reason.length() < 2 || reason.length() > 500) {
			throw invalid("사유는 2~500자입니다");
		}
		DisputeRow d = repo.lock(id).orElseThrow(ApiException::notFound);
		if (d.status() != DisputeStatus.OPEN || d.warState() != WarState.DISPUTE) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_DECIDED", "이미 판정된 분쟁입니다");
		}
		boolean noShow = d.kind() == DisputeKind.NOSHOW;
		Sides sides = sides(d);
		String label = "클랜대전 · [" + d.a().tag() + "] vs [" + d.b().tag() + "]";

		if ("VOID".equals(outcome)) {
			repo.voidWar(d.warId());
			repo.decide(d.id(), "VOID", null, reason, admin.id());
			audit.write(admin, new Entry(noShow ? "노쇼 기각" : "분쟁 무효", Category.REVIEW, Tone.reject, "CLAN_WAR",
					d.warId().toString(), label, reason, null), ip);
			events.publishEvent(new WarEvents.Judged(d.warId(), true, noShow, reason, admin.userId()));
			return;
		}

		Team winner = "A".equals(outcome) ? sides.a() : sides.b();
		boolean winnerIsWarA = winner.id().equals(d.a().id());
		String win = noShow ? WarRules.forfeitScore(d.format()) : winnerScore(d, body.score(), winnerIsWarA);
		String scoreA = winnerIsWarA ? win : WarRules.flip(win);
		repo.decide(d.id(), winnerIsWarA ? "A" : "B", scoreA, reason, admin.id());
		wars.judge(d.warId(), scoreA, !noShow);
		audit.write(admin, new Entry("분쟁 판정 · " + winner.tag() + " " + win + (noShow ? " 몰수승" : " 승"),
				Category.REVIEW, Tone.approve, "CLAN_WAR", d.warId().toString(), label, reason, null), ip);
		events.publishEvent(new WarEvents.Judged(d.warId(), false, noShow, reason, admin.userId()));
	}

	// ─────────── 안쪽 ───────────

	/** 화면의 a · b — 노쇼면 a = 신고한 팀 */
	private record Sides(Team a, Team b) {
	}

	private Sides sides(DisputeRow d) {
		return sides(d, repo.evidence(d.warId()));
	}

	private static Sides sides(DisputeRow d, List<Evidence> evidence) {
		if (d.kind() != DisputeKind.NOSHOW) {
			return new Sides(d.a(), d.b());
		}
		UUID reporter = evidence.stream().filter(e -> e.kind() == EvidenceKind.NOSHOW).map(Evidence::teamId).findFirst()
			.orElse(d.a().id());
		return reporter.equals(d.a().id()) ? new Sides(d.a(), d.b()) : new Sides(d.b(), d.a());
	}

	/** 결과 불일치의 이긴 팀 기준 스코어 — 보낸 값, 비면 이긴 팀이 넣은 값 (자기 팀 승으로 넣었을 때) */
	private static String winnerScore(DisputeRow d, String score, boolean winnerIsWarA) {
		if (score == null || score.isBlank()) {
			String own = winnerIsWarA ? d.aReport() : d.bReport();
			if (own == null || !WarRules.wins(own)) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "SCORE_REQUIRED", "이긴 팀 기준 최종 스코어를 골라 주세요");
			}
			return own;
		}
		String s = WarRules.normalizeScore(d.format(), score);
		if (s == null || !WarRules.wins(s)) {
			throw invalid(d.format() + " 에서 이긴 팀 기준으로 고를 수 있는 스코어가 아닙니다");
		}
		return s;
	}

	// ─────────── 응답 모양 ───────────

	private ClanWarDispute map(DisputeRow d) {
		List<Evidence> evidence = repo.evidence(d.warId());
		Sides sides = sides(d, evidence);
		boolean noShow = d.kind() == DisputeKind.NOSHOW;
		boolean explained = evidence.stream().anyMatch(e -> e.kind() == EvidenceKind.EXPLAIN);
		DisputeSide a = side(d, sides.a(), evidence, noShow, true, explained);
		DisputeSide b = side(d, sides.b(), evidence, noShow, false, explained);
		return new ClanWarDispute(d.id().toString(), d.kind().name(), d.status().name(), Game.valueOf(d.game()).label(), d.format(),
				d.startsAt(), d.openedAt(), d.promo() ? true : null, a, b, notes(d, sides, a, b, explained),
				d.decidedAt(), d.status() == DisputeStatus.DECIDED ? decision(d) : null);
	}

	private static DisputeSide side(DisputeRow d, Team t, List<Evidence> evidence, boolean noShow, boolean first,
			boolean explained) {
		List<Evidence> mine = evidence.stream().filter(e -> e.teamId().equals(t.id())).toList();
		List<String> shots = mine.stream().flatMap(e -> e.shots().stream()).toList();
		String meta = t.league() == null ? "배치 중" : t.league();
		String score;
		Instant at;
		String memo = null;
		if (noShow) {
			Evidence e = mine.stream().filter(x -> x.kind() == (first ? EvidenceKind.NOSHOW : EvidenceKind.EXPLAIN)).findFirst()
				.orElse(null);
			score = first ? "노쇼 신고" : explained ? "소명" : "응답 없음";
			at = e == null ? null : e.at();
			memo = e == null ? null : e.text();
		}
		else {
			boolean isA = t.id().equals(d.a().id());
			String report = isA ? d.aReport() : d.bReport();
			score = report == null ? "미입력" : report;
			at = isA ? d.aReportedAt() : d.bReportedAt();
		}
		return new DisputeSide(t.tag(), t.clanName(), meta, t.rating(), score, at == null ? "" : at.toString(), shots,
				memo);
	}

	/** 서버가 만드는 메모 — [표시, 톤, 문구] */
	private List<List<String>> notes(DisputeRow d, Sides s, DisputeSide a, DisputeSide b, boolean explained) {
		var out = new ArrayList<List<String>>();
		if (d.kind() == DisputeKind.MISMATCH && d.aReport() != null && d.bReport() != null) {
			boolean aWins = WarRules.wins(d.aReport());
			boolean bWins = WarRules.wins(d.bReport());
			out.add(List.of("!", "danger", aWins && bWins ? "두 팀 모두 자기 팀 승리로 입력했어요"
					: !aWins && !bWins ? "두 팀 모두 패배로 입력했어요" : "승패는 같고 스코어만 달라요"));
		}
		boolean missing = a.shots().isEmpty() || b.shots().isEmpty();
		out.add(List.of(missing ? "!" : "✓", missing ? "danger" : "accent",
				"스크린샷 " + a.tag() + " " + a.shots().size() + "장 · " + b.tag() + " " + b.shots().size() + "장"));
		if (d.kind() == DisputeKind.NOSHOW && d.status() == DisputeStatus.OPEN) {
			out.add(explained ? List.of("✓", "accent", "소명이 들어왔어요")
					: List.of("!", "danger", "24시간 안에 소명이 없으면 자동으로 몰수승 처리돼요"));
		}
		out.add(List.of("·", "dim", "두 팀 이전 대전 " + repo.pastWars(d.warId(), d.a().id(), d.b().id()) + "회 · 분쟁 이력 "
				+ repo.pastDisputes(d.warId(), d.a().id(), d.b().id()) + "회"));
		if (d.kind() == DisputeKind.NOSHOW) {
			out.add(List.of("·", "dim", s.b().tag() + " 최근 30일 노쇼 신고 " + repo.noShowsAgainst(d.warId(), s.b().id()) + "건"));
		}
		return out;
	}

	/** "운영자 민지 · BSB 3 : 1 승 · 사유" / "운영자 민지 · 무효 · 사유" / "자동 처리 · RDX 노쇼 몰수승" */
	private static String decision(DisputeRow d) {
		boolean noShow = d.kind() == DisputeKind.NOSHOW;
		String who = d.deciderName() == null ? "자동 처리" : Admin.actorName(d.deciderLevel(), d.deciderName());
		if ("VOID".equals(d.outcome())) {
			return who + " · " + (noShow ? "노쇼 기각" : "무효") + " · " + d.reason();
		}
		boolean aWon = "A".equals(d.outcome());
		Team winner = aWon ? d.a() : d.b();
		Team loser = aWon ? d.b() : d.a();
		if (d.deciderName() == null) {
			return who + " · " + loser.tag() + " 노쇼 몰수승";
		}
		String win = aWon ? d.score() : WarRules.flip(d.score());
		return who + " · " + winner.tag() + " " + win + (noShow ? " 몰수승" : " 승") + " · " + d.reason();
	}

}
