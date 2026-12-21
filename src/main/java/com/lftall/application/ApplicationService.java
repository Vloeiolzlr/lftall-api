package com.lftall.application;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.error.ApiException.invalid;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.application.ApplicationDtos.ApplicationItem;
import com.lftall.application.ApplicationDtos.Applied;
import com.lftall.application.ApplicationDtos.ApplyRequest;
import com.lftall.application.ApplicationDtos.GuestApplyRequest;
import com.lftall.application.ApplicationDtos.MyApplication;
import com.lftall.application.ApplicationDtos.Notice;
import com.lftall.application.ApplicationDtos.Notified;
import com.lftall.application.ApplicationRepository.AppRow;
import com.lftall.application.ApplicationRepository.GuestCounts;
import com.lftall.application.ApplicationRepository.ListRow;
import com.lftall.application.ApplicationRepository.NoticeRow;
import com.lftall.application.ApplicationRepository.PostingRef;
import com.lftall.application.ApplicationRepository.ProfileRef;
import com.lftall.application.ApplyQuestions.Answer;
import com.lftall.application.ApplyQuestions.Question;
import com.lftall.application.ApplyQuestions.StoredAnswer;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Region;
import com.lftall.common.Enums;
import com.lftall.common.error.ApiException;
import com.lftall.posting.PostingKind;
import com.lftall.posting.PostingStatus;
import com.lftall.site.VisitService;
import com.lftall.upload.OwnedUploads;
import com.lftall.upload.UploadPurpose;
import com.lftall.upload.UploadService;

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
 * - 지원서 질문(#102): 공고에 질문이 있으면 답 + 동의(consent)가 있어야 지원. 답은 질문 글 사본과 함께 저장.
 *   파일 답은 비공개 지원서 파일 — 올린 본인 · 그 지원을 받은 구단만 열 수 있음 (관리자도 못 봄).
 *   취소하면 답을 바로 지우고, 공고 마감 90일 뒤에도 지움 (ApplyAnswerPurgeJob)
 * - 운영자가 대신 올린 공고(주인 없는 구단, #110)는 사이트 안 지원을 받지 않음 → 409 EXTERNAL_APPLY_ONLY
 * - 지원 포지션 (#121): 공고 포지션이 여러 개면 그중 하나를 골라야 함 (400 INVALID_POSITION), 하나면 그 포지션.
 *   snapshot.appliedPosition 에 저장 (그 전 지원은 없음)
 * - 비회원 지원 (#231): 로그인 없이 구단 질문만 답함. 질문 있는 공고만 (아니면 400 GUEST_APPLY_UNAVAILABLE).
 *   스냅샷은 지원 포지션만, 지원 메시지 없음. 취소 · 결과 알림 없음 (구단이 답에서 받은 연락처로 직접 연락).
 *   같은 IP 10분 3번 · 하루 20번 넘으면 429 TOO_MANY_REQUESTS. 파일 답은 비회원이 올린 아직 안 쓴 파일만
 */
@Service
public class ApplicationService {

	private static final int MAX_MESSAGE = 1000;
	private static final int MAX_MEMO = 300;
	/** 비회원 지원 횟수 제한 — 같은 IP 10분 · 하루 (#231) */
	static final int GUEST_TEN_MINUTES = 3;
	static final int GUEST_DAY = 20;

	/** applications.snapshot 모양. 값은 DB 모양(OW2 · KR) — 응답에서 표시값으로 바꿈. appliedPosition = 지원 포지션 (#121) */
	public record Snapshot(String playerId, String nickname, String level, String game, String position,
			String currentTier, String region, String appliedPosition) {
	}

	private final ApplicationRepository applications;
	private final JsonMapper json;
	private final ApplicationEventPublisher events;
	private final UploadService uploads;
	private final OwnedUploads owned;
	private final VisitService visits;

	public ApplicationService(ApplicationRepository applications, JsonMapper json, ApplicationEventPublisher events,
			UploadService uploads, OwnedUploads owned, VisitService visits) {
		this.applications = applications;
		this.json = json;
		this.events = events;
		this.uploads = uploads;
		this.owned = owned;
		this.visits = visits;
	}

	/** POST /api/postings/{id}/applications */
	@Transactional
	public Applied apply(String postingId, ApplyRequest body, AuthSession viewer) {
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 지원할 수 있습니다");
		}
		PostingRef posting = visiblePosting(postingId);
		if (posting.ownerUserId() == null) {
			throw new ApiException(HttpStatus.CONFLICT, "EXTERNAL_APPLY_ONLY", "이 공고는 팀의 지원 링크로 지원해 주세요");
		}
		if (posting.status() != PostingStatus.OPEN) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "POSTING_CLOSED", "마감된 공고입니다");
		}
		if (applications.findActive(posting.id(), viewer.userId()).isPresent()) {
			throw alreadyApplied();
		}
		Snapshot snapshot = snapshot(applications.findProfile(viewer.userId()).orElse(null), posting.kind(),
				appliedPosition(posting, body == null ? null : body.position()));
		String text = body == null || body.message() == null ? "" : body.message().strip();
		if (text.length() > MAX_MESSAGE) {
			throw invalid("지원 메시지는 " + MAX_MESSAGE + "자까지입니다");
		}
		String answers = answers(posting, body == null ? null : body.consent(), body == null ? null : body.answers(),
				url -> uploads.applyFileId(url)
						.filter(id -> owned.isOwnPrivate(viewer.userId(), UploadPurpose.APPLY_FILE, id)).isPresent());
		try {
			AppRow row = applications.insert(posting.id(), viewer.userId(), text, json.writeValueAsString(snapshot),
					answers);
			events.publishEvent(new ApplicationEvents.Received(row.id(), viewer.userId()));
			return new Applied(row.id().toString(), row.appliedAt());
		}
		catch (DuplicateKeyException e) { // 동시에 두 번 누른 경우
			throw alreadyApplied();
		}
	}

	/**
	 * POST /api/postings/{id}/applications/guest — 비회원 지원 (#231). ip = 요청한 사람 IP (저장은 해시로만).
	 * 막는 순서: 공고 없음 · 숨김 404 → 대신 올린 공고 409 → 마감 400 → 질문 없음 400 → 횟수 429 → 포지션 · 답 검사
	 */
	@Transactional
	public Applied applyGuest(String postingId, GuestApplyRequest body, String ip) {
		PostingRef posting = visiblePosting(postingId);
		if (posting.ownerUserId() == null) {
			throw new ApiException(HttpStatus.CONFLICT, "EXTERNAL_APPLY_ONLY", "이 공고는 팀의 지원 링크로 지원해 주세요");
		}
		if (posting.status() != PostingStatus.OPEN) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "POSTING_CLOSED", "마감된 공고입니다");
		}
		if (questions(posting).isEmpty()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "GUEST_APPLY_UNAVAILABLE", "이 공고는 로그인한 뒤 지원할 수 있어요");
		}
		byte[] ipHash = visits.guestIpHash(ip);
		GuestCounts recent = applications.guestCounts(ipHash);
		if (recent.lastTenMinutes() >= GUEST_TEN_MINUTES || recent.lastDay() >= GUEST_DAY) {
			throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "지원을 너무 많이 보냈어요. 잠시 뒤에 다시 해 주세요");
		}
		Snapshot snapshot = new Snapshot(null, null, null, null, null, null, null,
				appliedPosition(posting, body == null ? null : body.position()));
		String answers = answers(posting, body == null ? null : body.consent(), body == null ? null : body.answers(),
				url -> uploads.applyFileId(url).filter(id -> applications.isFreeGuestFile(id, url)).isPresent());
		AppRow row = applications.insertGuest(posting.id(), json.writeValueAsString(snapshot), answers, ipHash);
		events.publishEvent(new ApplicationEvents.Received(row.id(), null));
		return new Applied(row.id().toString(), row.appliedAt());
	}

	/** GET /api/postings/{id}/applications/me — 지원 중이 아니면 404 */
	@Transactional(readOnly = true)
	public MyApplication mine(String postingId, AuthSession viewer) {
		AppRow row = applications.findActive(uuid(postingId), viewer.userId()).orElseThrow(ApiException::notFound);
		Snapshot s = json.readValue(row.snapshotJson(), Snapshot.class);
		return new MyApplication(row.id().toString(), row.appliedAt(), row.message(), storedAnswers(row),
				s.appliedPosition());
	}

	/** GET /api/applications/files/{id} — 지원서 파일을 여는 5분짜리 서명 URL. 볼 수 없으면 404 */
	@Transactional(readOnly = true)
	public String applyFile(String uploadId, AuthSession viewer) {
		UUID id = uuid(uploadId);
		if (!applications.canViewApplyFile(viewer.userId(), id, uploads.applyFileUrl(id))) {
			throw ApiException.notFound();
		}
		return uploads.applyFileSignedUrl(id);
	}

	/** DELETE /api/postings/{id}/applications/me — 마감된 공고도 취소 가능 */
	@Transactional
	public void cancel(String postingId, AuthSession viewer) {
		if (!applications.cancel(uuid(postingId), viewer.userId())) {
			throw ApiException.notFound();
		}
	}

	/** 검토 안 한 지원 알림까지 기다리는 날 (#181) */
	static final int REMIND_DAYS = 7;

	/**
	 * 7일 넘게 「검토 중」인 지원을 공고마다 묶어 구단에 알림 한 번 (ApplicationReminderJob, #181).
	 * 모집 중 · 숨기지 않은 · 구단 계정이 있는 공고만, 지원마다 한 번만. 보낸 공고 수
	 */
	@Transactional
	public int remindWaiting() {
		var waiting = applications.waitingReview(REMIND_DAYS);
		for (var w : waiting) {
			events.publishEvent(new ApplicationEvents.Waiting(w.postingId(), w.count()));
			applications.markReminded(w.postingId(), REMIND_DAYS);
		}
		return waiting.size();
	}

	/** GET /api/org/postings/{id}/applications — 열면 구단 확인 시각 · 그 공고 지원 알림 읽음 (#181) */
	@Transactional
	public List<ApplicationItem> list(String postingId, AuthSession viewer) {
		PostingRef posting = ownedPosting(postingId, viewer);
		applications.markOrgViewed(posting.id(), viewer.userId());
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
		ApplicationStatus s = Enums.of(ApplicationStatus.class, status);
		if (s == null) {
			throw invalid("status 는 REVIEW · HOLD · PASS · FAIL 중 하나입니다");
		}
		PostingRef posting = ownedPosting(postingId, viewer);
		AppRow app = applications.lockActive(posting.id(), uuid(applicationId)).orElseThrow(ApiException::notFound);
		applications.updateStatus(app.id(), s);
		if (app.guest() || (s != ApplicationStatus.PASS && s != ApplicationStatus.FAIL)) { // 비회원은 알림 받을 곳이 없음
			return new Notified(null);
		}
		String last = applications.lastNoticeKind(app.id()).orElse(null);
		if (s.name().equals(last)) {
			return new Notified(null); // 같은 결과는 다시 안 보냄
		}
		// 처음이면 결과 알림, 뒤집혔으면(last != null) "결과 변경" 알림
		NoticeRow sent = applications.addNotice(app.id(), s.name());
		events.publishEvent(new ApplicationEvents.Decided(app.id(), s, last != null, viewer.userId()));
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

	/** 지원 포지션 — 공고 포지션이 하나면 그것, 여러 개면 보낸 값이 그중 하나여야 함 */
	private static String appliedPosition(PostingRef posting, String position) {
		String v = position == null ? null : position.strip();
		if (posting.positions().size() == 1 && (v == null || v.isEmpty())) {
			return posting.positions().getFirst();
		}
		if (v == null || !posting.positions().contains(v)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_POSITION",
					"지원할 포지션을 공고 포지션(" + String.join(", ", posting.positions()) + ") 중에서 골라 주세요");
		}
		return v;
	}

	private List<Question> questions(PostingRef posting) {
		return List.of(json.readValue(posting.questionsJson(), Question[].class));
	}

	/**
	 * 지원서 답 검사 → 저장할 JSON. 질문 없는 공고면 null (답 · 동의는 무시).
	 * fileOk = FILE 답의 주소가 낼 수 있는 파일인지 (회원: 본인 파일 · 비회원: 비회원이 올린 안 쓴 파일)
	 */
	private String answers(PostingRef posting, Boolean consent, List<Answer> given, Predicate<String> fileOk) {
		List<Question> questions = questions(posting);
		if (questions.isEmpty()) {
			return null;
		}
		if (!Boolean.TRUE.equals(consent)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "CONSENT_REQUIRED", "구단에 답변을 보내는 데 동의해 주세요");
		}
		return json.writeValueAsString(ApplyQuestions.answers(questions, given, fileOk));
	}

	private List<StoredAnswer> storedAnswers(AppRow row) {
		return row.answersJson() == null ? null : List.of(json.readValue(row.answersJson(), StoredAnswer[].class));
	}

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
	private static Snapshot snapshot(ProfileRef p, PostingKind postingKind, String appliedPosition) {
		boolean staff = postingKind == PostingKind.STAFF;
		boolean ok = p != null && p.game() != null && p.region() != null && p.level() != null
				&& (!p.roles().contains("PLAYER") || (p.position() != null && p.currentTier() != null))
				&& (!p.roles().contains("STAFF") || p.staffPosition() != null)
				&& p.roles().contains(staff ? "STAFF" : "PLAYER");
		if (!ok) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "PROFILE_INCOMPLETE", "프로필을 먼저 채워 주세요");
		}
		return new Snapshot(p.id().toString(), p.nickname(), p.level(), p.game(),
				staff ? p.staffPosition() : p.position(), staff ? p.staffCareer() : p.currentTier(), p.region(),
				appliedPosition);
	}

	private ApplicationItem toItem(ListRow r, List<Notice> notices) {
		AppRow a = r.app();
		Snapshot s = json.readValue(a.snapshotJson(), Snapshot.class);
		if (a.guest()) { // 비회원 (#231) — 답 · 지원 포지션 · 상태 · 메모만
			return new ApplicationItem(a.id().toString(), null, null, null, null, null, null, null, a.appliedAt(), null,
					null, null, a.status().name(), a.memo(), null, storedAnswers(a), a.answersPurgedAt(),
					s.appliedPosition(), true);
		}
		return new ApplicationItem(a.id().toString(), s.playerId(), s.nickname(), s.level(),
				s.game() == null ? null : Game.valueOf(s.game()).label(), s.position(), s.currentTier(),
				s.region() == null ? null : Region.valueOf(s.region()).label(), a.appliedAt(), a.message(),
				r.email(), r.discord(), a.status().name(), a.memo(), notices, storedAnswers(a), a.answersPurgedAt(),
				s.appliedPosition(), null);
	}

	private static ApiException alreadyApplied() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_APPLIED", "이미 지원한 공고입니다");
	}

}
