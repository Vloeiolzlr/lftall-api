package com.lftall.tournament;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.AuditLog;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.tournament.TournamentAdminService.Poster;
import com.lftall.tournament.TournamentAdminService.ReasonBody;
import com.lftall.tournament.TournamentDtos.Created;
import com.lftall.tournament.TournamentDtos.MyTip;
import com.lftall.tournament.TournamentDtos.TipForm;
import com.lftall.tournament.TournamentTipRepository.AdminTipRow;
import com.lftall.tournament.TournamentTipRepository.Tip;

/**
 * 대회 제보하기 (#150, 2026-12-02 결정).
 * - 로그인한 회원 누구나 원문 링크(https)만으로 제보, 게임 · 한 줄 메모는 선택. 회원 1명당 하루(24시간) 10건
 * - 제보는 목록에 바로 안 뜨고 관리자 "대회 관리 · 공유된 대회"에 쌓임 (새 공유마다 관리자 DM)
 * - 관리자가 그 제보로 글을 쓰면(POST /api/tournaments + tipId) USED + 제보자 알림, 닫으면 CLOSED(사유 필수) + 제보자 알림
 * - 회원이 대회 글을 직접 올리는 것도 그대로 됨
 */
@Service
public class TournamentTipService {

	public static final int DAILY_MAX = 10;
	static final int MEMO_MAX = 200;
	static final int LIST_LIMIT = 200;

	/** 관리자 목록 한 줄. duplicateOf = 원문 링크가 같은 대회 글 id (있으면) */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminTip(String id, String sourceUrl, String game, String memo, String status,
			String tournamentId, String closeReason, String duplicateOf, Poster reporter, Instant createdAt,
			Instant handledAt) {
	}

	private final TournamentTipRepository repo;
	private final TournamentRepository tournaments;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;

	public TournamentTipService(TournamentTipRepository repo, TournamentRepository tournaments, AuditLog audit,
			ApplicationEventPublisher events) {
		this.repo = repo;
		this.tournaments = tournaments;
		this.audit = audit;
		this.events = events;
	}

	// ─────────── 회원 ───────────

	@Transactional
	public Created create(AuthSession me, TipForm f) {
		TournamentService.requireLogin(me);
		if (f == null) {
			throw ApiException.invalid("공유할 대회 링크를 보내 주세요");
		}
		String url = TournamentService.https(f.sourceUrl(), "원문 링크(sourceUrl)");
		if (url == null) {
			throw ApiException.invalid("원문 링크(sourceUrl)를 넣어 주세요");
		}
		String game = f.game() == null || f.game().isBlank() ? null : TournamentService.game(f.game());
		String memo = f.memo() == null || f.memo().isBlank() ? null : f.memo().strip();
		if (memo != null && memo.length() > MEMO_MAX) {
			throw ApiException.invalid("메모(memo)는 " + MEMO_MAX + "자까지입니다");
		}
		if (repo.countSince(me.userId(), Instant.now().minus(Duration.ofDays(1))) >= DAILY_MAX) {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_TIPS",
					"대회 공유는 하루에 " + DAILY_MAX + "건까지 할 수 있습니다");
		}
		UUID id = repo.insert(me.userId(), url, game, memo);
		events.publishEvent(new TournamentEvents.NeedsReview(
				tournaments.adminUserIds(), host(url), "새 대회 공유", me.userId()));
		return new Created(id.toString());
	}

	@Transactional(readOnly = true)
	public List<MyTip> mine(AuthSession me) {
		TournamentService.requireLogin(me);
		return repo.mine(me.userId()).stream()
			.map(t -> new MyTip(t.id().toString(), t.sourceUrl(), t.game(), t.memo(), t.status().name(),
					t.tournamentId() == null ? null : t.tournamentId().toString(), t.closeReason(), t.createdAt()))
			.toList();
	}

	// ─────────── 관리자 ───────────

	/** ?status=OPEN · USED · CLOSED (없으면 전체) */
	@Transactional(readOnly = true)
	public List<AdminTip> list(String status) {
		String s = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
		TipStatus filter = Enums.of(TipStatus.class, s);
		if (s != null && filter == null) {
			throw ApiException.invalid("status 는 OPEN · USED · CLOSED 중 하나입니다");
		}
		return repo.adminList(filter, LIST_LIMIT).stream().map(TournamentTipService::map).toList();
	}

	/** 제보 닫기 — 열린 제보만 (409 TIP_NOT_OPEN), 사유는 제보자에게 그대로 전달 */
	@Transactional
	public void close(Admin admin, UUID id, ReasonBody body, String ip) {
		Tip t = lockOpen(id);
		String reason = body.reason().strip();
		repo.close(t.id(), reason);
		audit.write(admin, new Entry("공유된 대회 닫기", Category.REVIEW, Tone.reject, "TOURNAMENT_TIP", t.id().toString(),
				"대회 공유 · " + host(t.sourceUrl()), reason, "tournaments"), ip);
		events.publishEvent(new TournamentEvents.TipClosed(t.userId(), reason, admin.userId()));
	}

	/** 열린 제보 잠금 (없으면 404, 이미 처리했으면 409 TIP_NOT_OPEN) — 글 쓰기 · 닫기 공통 */
	Tip lockOpen(UUID id) {
		Tip t = repo.lock(id).orElseThrow(ApiException::notFound);
		if (t.status() != TipStatus.OPEN) {
			throw new ApiException(HttpStatus.CONFLICT, "TIP_NOT_OPEN", "이미 처리한 대회 공유입니다");
		}
		return t;
	}

	/** 제보로 쓴 글 → USED + 제보자 알림 (TournamentService.create 가 부름) */
	void used(Tip t, UUID tournamentId, String title, UUID actor) {
		repo.markUsed(t.id(), tournamentId);
		events.publishEvent(new TournamentEvents.TipUsed(t.userId(), tournamentId, title, actor));
	}

	private static AdminTip map(AdminTipRow a) {
		Tip t = a.tip();
		return new AdminTip(t.id().toString(), t.sourceUrl(), t.game(), t.memo(), t.status().name(),
				t.tournamentId() == null ? null : t.tournamentId().toString(), t.closeReason(),
				a.duplicateOf() == null ? null : a.duplicateOf().toString(),
				new Poster(t.userId().toString(), a.reporterName(), a.reporterRole()), t.createdAt(), t.handledAt());
	}

	/** 알림 · 처리 기록용 짧은 이름 = 원문 주소의 호스트 (예: forms.gle) */
	static String host(String url) {
		try {
			String h = URI.create(url).getHost();
			return h == null ? url : h.toLowerCase(java.util.Locale.ROOT);
		}
		catch (IllegalArgumentException e) {
			return url;
		}
	}

}
