package com.lftall.tournament;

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
import com.lftall.common.ReviewStatus;
import com.lftall.common.error.ApiException;
import com.lftall.tournament.TournamentRepository.AdminRow;
import com.lftall.tournament.TournamentRepository.Row;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 대회 게시판 관리 (#146). 관리자 API 라 비관리자는 404 (AdminService.current), 모든 처리는 처리 기록(audit_log)
 * - 승인: 대기 · 반려 → 공개 + 등록자 알림. 원문 링크가 같은 공개 글이 있으면 409 DUPLICATE_SOURCE (#150). 이미 공개인데 "수정됨"이면 수정 확인(표시만 끔), 아니면 409 ALREADY_APPROVED
 * - 반려: 대기 글만 (409 NOT_PENDING), 사유 필수 → 등록자에게 사유와 함께 알림
 * - 숨김 · 해제: 언제든 (409 ALREADY_HIDDEN · NOT_HIDDEN), 등록자 알림
 * - 삭제: 최고관리자만 (공고 삭제와 같음, 403 SUPER_ONLY), 사유 필수
 */
@Service
public class TournamentAdminService {

	static final int LIST_LIMIT = 200;

	// ─────────── 요청 · 응답 ───────────

	public record MemoBody(@Size(max = 500, message = "메모는 500자까지입니다") String memo) {
	}

	/** 반려 · 숨김 · 삭제 사유 — 등록자에게 그대로 전달 */
	public record ReasonBody(
			@NotBlank(message = "사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자까지입니다") String reason) {
	}

	/** 관리자 목록 한 줄. edited = 승인 뒤 등록자가 고쳐서 확인 필요 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AdminTournament(String id, String badge, String title, String game, String gameName,
			String hostName, String sourceUrl, String signupUrl, Instant signupEndsAt, Instant startsAt,
			Instant endsAt, String prize, String conditions, String body, String posterUrl, List<String> images,
			String status,
			String rejectReason, Instant editedAt, boolean hidden, String hiddenReason, boolean closed,
			boolean canceled, Poster poster, Instant createdAt, Instant updatedAt, String organizerName,
			String sponsorName) {
	}

	/** 등록자 — role 은 지금 역할 (PLAYER · ORG · HOST · ADMIN) */
	public record Poster(String userId, String name, String role) {
	}

	private final TournamentRepository repo;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final TournamentService tournaments;

	public TournamentAdminService(TournamentRepository repo, AuditLog audit, ApplicationEventPublisher events,
			TournamentService tournaments) {
		this.repo = repo;
		this.audit = audit;
		this.events = events;
		this.tournaments = tournaments;
	}

	/** ?status=PENDING · APPROVED · REJECTED · EDITED · HIDDEN (없으면 전체) */
	@Transactional(readOnly = true)
	public List<AdminTournament> list(String status) {
		String s = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
		if (s != null && !List.of("PENDING", "APPROVED", "REJECTED", "EDITED", "HIDDEN").contains(s)) {
			throw ApiException.invalid("status 는 PENDING · APPROVED · REJECTED · EDITED · HIDDEN 중 하나입니다");
		}
		Instant now = Instant.now();
		return repo.adminList(s, LIST_LIMIT).stream().map(r -> map(r, now)).toList();
	}

	@Transactional
	public void approve(Admin admin, UUID id, String memo, String ip) {
		Row t = lock(id);
		if (t.status() == ReviewStatus.APPROVED) {
			if (t.editedAt() == null) {
				throw new ApiException(HttpStatus.CONFLICT, "ALREADY_APPROVED", "이미 승인된 글입니다");
			}
			repo.clearEdited(t.id());
			audit.write(admin, entry("수정 확인", Category.REVIEW, Tone.approve, t, memo(memo)), ip);
			return;
		}
		tournaments.rejectDuplicate(t.sourceUrl(), t.id()); // 같은 원문의 공개 글이 있으면 409 DUPLICATE_SOURCE (#150)
		repo.approve(t.id());
		audit.write(admin, entry("승인", Category.REVIEW, Tone.approve, t, memo(memo)), ip);
		events.publishEvent(new TournamentEvents.Approved(t.userId(), t.id(), t.title(), admin.userId()));
	}

	@Transactional
	public void reject(Admin admin, UUID id, ReasonBody body, String ip) {
		Row t = lock(id);
		if (t.status() != ReviewStatus.PENDING) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_PENDING", "승인 대기 중인 글만 반려할 수 있습니다");
		}
		String reason = body.reason().strip();
		repo.reject(t.id(), reason);
		audit.write(admin, entry("반려", Category.REVIEW, Tone.reject, t, reason), ip);
		events.publishEvent(new TournamentEvents.Rejected(t.userId(), t.id(), t.title(), reason, admin.userId()));
	}

	@Transactional
	public void hide(Admin admin, UUID id, ReasonBody body, String ip) {
		Row t = lock(id);
		if (t.hiddenAt() != null) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_HIDDEN", "이미 숨긴 글입니다");
		}
		String reason = body.reason().strip();
		repo.hide(t.id(), reason);
		audit.write(admin, entry("숨김", Category.CONTENT, Tone.hide, t, reason), ip);
		events.publishEvent(new TournamentEvents.Hidden(t.userId(), t.id(), t.title(), true, reason, admin.userId()));
	}

	@Transactional
	public void unhide(Admin admin, UUID id, String memo, String ip) {
		Row t = lock(id);
		if (t.hiddenAt() == null) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_HIDDEN", "숨긴 글이 아닙니다");
		}
		repo.unhide(t.id());
		audit.write(admin, entry("숨김 해제", Category.CONTENT, Tone.approve, t, memo(memo)), ip);
		events.publishEvent(new TournamentEvents.Hidden(t.userId(), t.id(), t.title(), false, null, admin.userId()));
	}

	@Transactional
	public void delete(Admin admin, UUID id, ReasonBody body, String ip) {
		if (!admin.isSuper()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "SUPER_ONLY", "대회 글 삭제는 최고관리자만 할 수 있습니다");
		}
		Row t = lock(id);
		String reason = body.reason().strip();
		repo.delete(t.id());
		audit.write(admin, entry("삭제", Category.IRREVERSIBLE, Tone.reject, t, reason), ip);
		events.publishEvent(new TournamentEvents.Deleted(t.userId(), t.title(), reason, admin.userId()));
	}

	private Row lock(UUID id) {
		return repo.lock(id).orElseThrow(ApiException::notFound);
	}

	private static AdminTournament map(AdminRow a, Instant now) {
		Row t = a.t();
		return new AdminTournament(t.id().toString(), t.badge(), t.title(), t.game(), t.gameName(), t.hostName(),
				t.sourceUrl(), t.signupUrl(), t.signupEndsAt(), t.startsAt(), t.endsAt(), t.prize(), t.conditions(),
				t.body(), t.cover(), t.images(), t.status().name(), t.rejectReason(), t.editedAt(), t.hiddenAt() != null,
				t.hiddenReason(), t.closed(now), t.canceledAt() != null,
				new Poster(t.userId().toString(), a.posterName(), a.posterRole()), t.createdAt(), t.updatedAt(),
				t.organizerName(), t.sponsorName());
	}

	/** 처리 기록 대상 — "대회 · OO컵", 바로가기 /admin/tournaments */
	private static Entry entry(String action, Category category, Tone tone, Row t, String note) {
		return new Entry(action, category, tone, "TOURNAMENT", t.id().toString(), "대회 · " + t.title(), note,
				"tournaments");
	}

	private static String memo(String memo) {
		return memo == null || memo.isBlank() ? null : memo.strip();
	}

}
