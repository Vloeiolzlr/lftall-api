package com.lftall.application;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.application.ApplicationDtos.Applied;
import com.lftall.application.ApplicationDtos.ApplicationItem;
import com.lftall.application.ApplicationDtos.MyApplication;
import com.lftall.application.ApplicationDtos.Notice;
import com.lftall.application.ApplicationDtos.Notified;
import com.lftall.application.ApplicationRepository.AppRow;
import com.lftall.application.ApplicationRepository.ListRow;
import com.lftall.application.ApplicationRepository.NoticeRow;
import com.lftall.application.ApplicationRepository.PostingRef;
import com.lftall.application.ApplicationRepository.ProfileRef;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.notification.Notifier;

import tools.jackson.databind.json.JsonMapper;

/**
 * 공고 지원 · 지원자 처리 (2026-10-12 결정, #13)
 * - 지원은 PLAYER 만. 지원 시점 프로필을 snapshot 에 저장 (닉네임 · 레벨 · 게임 · 포지션 · 티어 · 지역)
 *   스태프 공고면 포지션 = 스태프 직무, 티어 = 스태프 경력
 * - 프로필이 선수 목록에 나올 만큼 채워져 있어야 함 (아니면 PROFILE_INCOMPLETE). 공고와 게임이 달라도 지원 가능
 * - 취소하면 구단 목록에서 빠지고, 같은 공고에 다시 지원할 수 있음
 * - 지원자 목록 · 상태 · 메모는 공고를 올린 구단만. 마감된 공고도 가능
 * - 결과 알림은 결과마다 한 번: application_notices 기록 + 응답 notified + 선수에게 사이트 알림 (#33).
 *   새 지원자는 구단에게 사이트 알림 (#33). 디스코드 DM · 이메일은 5-2 단계
 */
@Service
public class ApplicationService {

	private static final Set<String> STATUSES = Set.of("REVIEW", "HOLD", "PASS", "FAIL");
	private static final int MAX_MESSAGE = 1000;
	private static final int MAX_MEMO = 300;

	/** applications.snapshot 모양. 값은 DB 모양(OW2 · KR) — 응답에서 표시값으로 바꿈 */
	public record Snapshot(String playerId, String nickname, String level, String game, String position,
			String currentTier, String region) {
	}

	private final ApplicationRepository applications;
	private final JsonMapper json;
	private final Notifier notifier;

	public ApplicationService(ApplicationRepository applications, JsonMapper json, Notifier notifier) {
		this.applications = applications;
		this.json = json;
		this.notifier = notifier;
	}

	/** POST /api/postings/{id}/applications */
	@Transactional
	public Applied apply(String postingId, String message, AuthSession viewer) {
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 지원할 수 있습니다");
		}
		PostingRef posting = visiblePosting(postingId);
		if (!"OPEN".equals(posting.status())) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "POSTING_CLOSED", "마감된 공고입니다");
		}
		if (applications.findActive(posting.id(), viewer.userId()).isPresent()) {
			throw alreadyApplied();
		}
		Snapshot snapshot = snapshot(applications.findProfile(viewer.userId()).orElse(null), posting.kind());
		String text = message == null ? "" : message.strip();
		if (text.length() > MAX_MESSAGE) {
			throw invalid("지원 메시지는 " + MAX_MESSAGE + "자까지입니다");
		}
		try {
			AppRow row = applications.insert(posting.id(), viewer.userId(), text, json.writeValueAsString(snapshot));
			notifier.applicationReceived(row.id(), viewer.userId());
			return new Applied(row.id().toString(), row.appliedAt());
		}
		catch (DuplicateKeyException e) { // 동시에 두 번 누른 경우
			throw alreadyApplied();
		}
	}

	/** GET /api/postings/{id}/applications/me — 지원 중이 아니면 404 */
	@Transactional(readOnly = true)
	public MyApplication mine(String postingId, AuthSession viewer) {
		AppRow row = applications.findActive(uuid(postingId), viewer.userId()).orElseThrow(ApiException::notFound);
		return new MyApplication(row.id().toString(), row.appliedAt(), row.message());
	}

	/** DELETE /api/postings/{id}/applications/me — 마감된 공고도 취소 가능 */
	@Transactional
	public void cancel(String postingId, AuthSession viewer) {
		if (!applications.cancel(uuid(postingId), viewer.userId())) {
			throw ApiException.notFound();
		}
	}

	/** GET /api/org/postings/{id}/applications */
	@Transactional(readOnly = true)
	public List<ApplicationItem> list(String postingId, AuthSession viewer) {
		PostingRef posting = ownedPosting(postingId, viewer);
		Map<UUID, List<Notice>> notices = applications.findNotices(posting.id()).stream()
				.collect(Collectors.groupingBy(NoticeRow::applicationId,
						Collectors.mapping(n -> new Notice(n.kind(), n.sentAt()), Collectors.toList())));
		return applications.findByPosting(posting.id()).stream()
				.map(r -> toItem(r, notices.getOrDefault(r.app().id(), List.of())))
				.toList();
	}

	/**
	 * PATCH /api/org/postings/{postingId}/applications/{applicationId}
	 * 합격 · 불합격이고 마지막으로 보낸 결과와 다르면 알림 한 건 기록 → notified. 그 외(보류 · 검토 중 · 같은 결과)는 null
	 */
	@Transactional
	public Notified setStatus(String postingId, String applicationId, String status, AuthSession viewer) {
		if (status == null || !STATUSES.contains(status)) {
			throw invalid("status 는 REVIEW · HOLD · PASS · FAIL 중 하나입니다");
		}
		PostingRef posting = ownedPosting(postingId, viewer);
		AppRow app = applications.lockActive(posting.id(), uuid(applicationId)).orElseThrow(ApiException::notFound);
		applications.updateStatus(app.id(), status);
		if (!"PASS".equals(status) && !"FAIL".equals(status)) {
			return new Notified(null);
		}
		String last = applications.lastNoticeKind(app.id()).orElse(null);
		if (status.equals(last)) {
			return new Notified(null); // 같은 결과는 다시 안 보냄
		}
		// 처음이면 결과 알림, 뒤집혔으면(last != null) "결과 변경" 알림
		NoticeRow sent = applications.addNotice(app.id(), status);
		notifier.applicationResult(app.id(), status, last != null, viewer.userId());
		return new Notified(new Notice(sent.kind(), sent.sentAt()));
	}

	/** PUT …/memo — 300자, 비우면 지움 */
	@Transactional
	public void saveMemo(String postingId, String applicationId, String memo, AuthSession viewer) {
		String text = memo == null ? "" : memo.strip();
		if (text.length() > MAX_MEMO) {
			throw invalid("메모는 " + MAX_MEMO + "자까지입니다");
		}
		PostingRef posting = ownedPosting(postingId, viewer);
		AppRow app = applications.lockActive(posting.id(), uuid(applicationId)).orElseThrow(ApiException::notFound);
		applications.updateMemo(app.id(), text.isEmpty() ? null : text);
	}

	// ─────────── 안쪽 ───────────

	/** 남에게 보이는 공고. 없거나 숨겼으면 404 */
	private PostingRef visiblePosting(String postingId) {
		PostingRef p = applications.findPosting(uuid(postingId)).orElseThrow(ApiException::notFound);
		if (p.hidden()) {
			throw ApiException.notFound();
		}
		return p;
	}

	/** 우리 구단 공고만. 없으면 404, 남의 것이면 403 NOT_POSTING_OWNER */
	private PostingRef ownedPosting(String postingId, AuthSession viewer) {
		PostingRef p = applications.findPosting(uuid(postingId)).orElseThrow(ApiException::notFound);
		if (viewer.role() != User.Role.ORG || !viewer.userId().equals(p.ownerUserId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_POSTING_OWNER", "우리 구단 공고의 지원자만 볼 수 있습니다");
		}
		return p;
	}

	/** 프로필 → 스냅샷. 선수 목록에 나올 만큼 안 채웠거나 공고 종류의 역할이 없으면 PROFILE_INCOMPLETE */
	private static Snapshot snapshot(ProfileRef p, String postingKind) {
		boolean staff = "STAFF".equals(postingKind);
		boolean ok = p != null && p.game() != null && p.region() != null && p.level() != null
				&& (!p.roles().contains("PLAYER") || (p.position() != null && p.currentTier() != null))
				&& (!p.roles().contains("STAFF") || p.staffPosition() != null)
				&& p.roles().contains(staff ? "STAFF" : "PLAYER");
		if (!ok) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "PROFILE_INCOMPLETE", "프로필을 먼저 채워 주세요");
		}
		return new Snapshot(p.id().toString(), p.nickname(), p.level(), p.game(),
				staff ? p.staffPosition() : p.position(), staff ? p.staffCareer() : p.currentTier(), p.region());
	}

	private ApplicationItem toItem(ListRow r, List<Notice> notices) {
		AppRow a = r.app();
		Snapshot s = json.readValue(a.snapshotJson(), Snapshot.class);
		return new ApplicationItem(a.id().toString(), s.playerId(), s.nickname(), s.level(),
				s.game() == null ? null : Game.valueOf(s.game()).label(), s.position(), s.currentTier(),
				s.region() == null ? null : Region.valueOf(s.region()).label(), a.appliedAt(), a.message(),
				r.email(), r.discord(), a.status(), a.memo(), notices);
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static ApiException alreadyApplied() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_APPLIED", "이미 지원한 공고입니다");
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
