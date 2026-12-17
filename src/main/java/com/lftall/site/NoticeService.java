package com.lftall.site;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.common.error.ApiException;
import com.lftall.site.NoticeRepository.Fields;
import com.lftall.site.NoticeRepository.Row;
import com.lftall.site.SiteDtos.AdminNotice;
import com.lftall.site.SiteDtos.InfoRow;
import com.lftall.site.SiteDtos.Notice;
import com.lftall.site.SiteDtos.NoticeId;
import com.lftall.site.SiteDtos.NoticeInput;
import com.lftall.site.SiteDtos.Reach;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서비스 공지 (2026-10-13 결정, #49). SUPER · OPERATOR 둘 다. start · end 는 한국 시각 "YYYY-MM-DDTHH:mm" (DB 는 UTC)
 * - 임시저장: 새 공지는 POST, PUT 은 임시저장 공지만 (409 NOTICE_NOT_DRAFT)
 * - 게시: 아이디가 "new-…" 면 새로 만들며 게시. start 가 미래 → 예약, 비었거나 지남 → 게시 중. end 가 지났거나 start ≥ end → 400.
 *   게시 중 공지에 다시 게시 = 내용 저장, 종료된 공지도 다시 게시 가능. 상단 띠를 켜고 게시하면 기존 띠 공지의 띠만 꺼짐
 * - 알림: sendNow 이고 아직 안 보냈을 때만 — 지금 게시면 바로, 예약이면 시작 시각에 큐에 넣음 (sent 잠금, 다시 안 보냄)
 * - 내리기: 게시 중 · 예약만 (409 NOTICE_NOT_LIVE), 띠 해제. 삭제: 임시저장 · 종료만 (409 NOTICE_LIVE)
 * - summary 는 null, info 는 [] 그대로 (관리자 화면에 칸이 없음)
 * - 처리 기록 SITE (공지 임시저장 · 게시 · 예약 · 수정 · 내리기 · 삭제), 바로가기 notices
 * - 새 글 수 (#124): 게시일(한국 날짜)이 오늘부터 3일 이내이고, 회원이 공지사항을 마지막으로 연 뒤 게시된 공지. 열면 지금 시각으로 기록
 */
@Service
public class NoticeService {

	static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

	private static final TypeReference<List<InfoRow>> INFO = new TypeReference<>() {
	};

	private final NoticeRepository repo;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;

	public NoticeService(NoticeRepository repo, AuditLog audit, ApplicationEventPublisher events, JsonMapper json) {
		this.repo = repo;
		this.audit = audit;
		this.events = events;
		this.json = json;
	}

	// ─────────── 관리자 ───────────

	@Transactional(readOnly = true)
	public List<AdminNotice> list() {
		return repo.all().stream().map(NoticeService::admin).toList();
	}

	/** POST /api/admin/notices — 새 임시저장 */
	@Transactional
	public NoticeId create(Admin admin, NoticeInput in, String ip) {
		Fields f = fields(in);
		UUID id = repo.insert(f);
		audit.write(admin, entry("공지 임시저장", id, f.title(), null), ip);
		return new NoticeId(id.toString());
	}

	/** PUT /api/admin/notices/{id} — 임시저장 공지 고치기 */
	@Transactional
	public NoticeId saveDraft(Admin admin, UUID id, NoticeInput in, String ip) {
		Row n = lock(id);
		if (!"DRAFT".equals(n.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "NOTICE_NOT_DRAFT", "임시저장 공지만 임시저장할 수 있습니다");
		}
		Fields f = fields(in);
		repo.update(id, f);
		audit.write(admin, entry("공지 임시저장", id, f.title(), null), ip);
		return new NoticeId(id.toString());
	}

	/** POST /api/admin/notices/{id}/publish — id 가 "new-…" 면 새로 만들며 게시 */
	@Transactional
	public NoticeId publish(Admin admin, String rawId, NoticeInput in, String ip) {
		Fields f = fields(in);
		if (f.title().isEmpty()) {
			throw invalid("제목을 입력해 주세요");
		}
		Instant now = Instant.now();
		if (f.endAt() != null && !f.endAt().isAfter(now)) {
			throw invalid("끝 시각이 이미 지났습니다");
		}
		Row before = null;
		UUID id;
		if (rawId.startsWith("new-")) {
			id = repo.insert(f);
		}
		else {
			id = uuid(rawId);
			before = lock(id);
		}
		boolean scheduled = f.startAt() != null && f.startAt().isAfter(now);
		String status = scheduled ? "SCHEDULED" : "PUBLISHED";
		Instant publishedAt = scheduled ? null
				: before != null && "PUBLISHED".equals(before.status()) ? before.publishedAt() : now;

		// 알림 잠금: 이미 보냈으면 그대로, 예약 대기 중이면 계속 대기 (시각만 따라감), 처음이면 sendNow 일 때만
		Instant sentAt = before == null ? null : before.sentAt();
		boolean pending = before != null && before.sendPending();
		boolean sendNow = false;
		if (pending || (sentAt == null && in.sendNow())) {
			if (scheduled) {
				sentAt = f.startAt();
				pending = true;
			}
			else {
				sentAt = now;
				pending = false;
				sendNow = true;
			}
		}
		if (!scheduled && f.pinned()) {
			repo.unpinOthers(id);
		}
		repo.publish(id, f, status, publishedAt, sentAt, pending);
		String note = sendNow ? send(id, f, admin.userId()) : pending ? "시작 시각에 알림 발송" : null;

		String action = scheduled ? "공지 예약"
				: before != null && "PUBLISHED".equals(before.status()) ? "공지 수정" : "공지 게시";
		audit.write(admin, entry(action, id, f.title(), note), ip);
		return new NoticeId(id.toString());
	}

	/** POST /api/admin/notices/{id}/end */
	@Transactional
	public void end(Admin admin, UUID id, String ip) {
		Row n = lock(id);
		if (!"PUBLISHED".equals(n.status()) && !"SCHEDULED".equals(n.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "NOTICE_NOT_LIVE", "게시 중이거나 예약된 공지만 내릴 수 있습니다");
		}
		repo.end(id);
		audit.write(admin, entry("공지 내리기", id, n.title(), n.sendPending() ? "예약 알림 취소" : null), ip);
	}

	/** DELETE /api/admin/notices/{id} */
	@Transactional
	public void delete(Admin admin, UUID id, String ip) {
		Row n = lock(id);
		if (!"DRAFT".equals(n.status()) && !"ENDED".equals(n.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "NOTICE_LIVE", "임시저장이나 종료된 공지만 삭제할 수 있습니다");
		}
		repo.delete(id);
		audit.write(admin, entry("공지 삭제", id, n.title(), null), ip);
	}

	/** GET /api/admin/notices/reach?audience= */
	@Transactional(readOnly = true)
	public Reach reach(String audience) {
		String a = audience == null || audience.isBlank() ? "ALL" : audience.strip().toUpperCase();
		if (!List.of("ALL", "PLAYER", "ORG", "HOST").contains(a)) {
			throw invalid("audience 는 ALL · PLAYER · ORG · HOST 중 하나입니다");
		}
		long[] r = repo.reach(a);
		return new Reach(r[0], r[1], r[2]);
	}

	// ─────────── 예약 작업 (NoticeJob) ───────────

	/** 시작 시각이 된 예약 공지 게시 (+ 대기 중 알림) · 끝 시각이 지난 공지 종료. [게시, 종료] 개수 */
	@Transactional
	public int[] tick() {
		Instant now = Instant.now();
		int ended = repo.endExpired(now);
		List<Row> due = repo.dueToStart(now);
		for (Row n : due) {
			if (n.endAt() != null && !n.endAt().isAfter(now)) { // 시작 전에 끝 시각까지 지남 → 바로 종료
				repo.end(n.id());
				ended++;
				continue;
			}
			if (n.pinned()) {
				repo.unpinOthers(n.id());
			}
			repo.start(n.id());
			if (n.sendPending()) {
				send(n.id(), new Fields(n.kind(), n.title(), n.body(), n.pinned(), n.startAt(), n.endAt(), n.mail(),
						n.dm(), n.audience()), null);
			}
		}
		return new int[] { due.size(), ended };
	}

	/** 알림 큐에 넣기 — 이벤트 공지는 수신 동의자만. 처리 기록 메모를 돌려줌 */
	private String send(UUID id, Fields f, UUID actor) {
		List<UUID> to = repo.recipients(f.audience(), "EVENT".equals(f.kind()));
		events.publishEvent(new NoticeEvents.Published(to, id, f.kind(), f.title(), f.body(), f.mail(), f.dm(), actor));
		String channels = f.mail() && f.dm() ? "이메일 · 디스코드 DM" : f.mail() ? "이메일" : f.dm() ? "디스코드 DM" : "사이트";
		String summary = "알림 " + to.size() + "명 · " + channels;
		repo.markSent(id, summary);
		return summary;
	}

	// ─────────── 사용자 ───────────

	@Transactional(readOnly = true)
	public List<Notice> published(String kind) {
		String k = kind == null || kind.isBlank() || "ALL".equalsIgnoreCase(kind) ? null : kind.strip().toUpperCase();
		if (k != null && !List.of("MAINT", "UPDATE", "POLICY", "EVENT").contains(k)) {
			throw invalid("kind 는 MAINT · UPDATE · POLICY · EVENT 중 하나입니다");
		}
		return repo.published(k).stream().map(this::notice).toList();
	}

	/** 없거나 내려간 공지 → 404 (프론트가 null 로 바꿈) */
	@Transactional(readOnly = true)
	public Notice published(UUID id) {
		return repo.published(id).map(this::notice).orElseThrow(ApiException::notFound);
	}

	/** 안 본 새 글 수 — 프론트 isNewNotice 와 같은 "게시 3일 이내" (한국 날짜 기준) */
	@Transactional(readOnly = true)
	public int unread(UUID userId) {
		Instant since = LocalDate.now(BannerService.ZONE).minusDays(3).atStartOfDay(BannerService.ZONE).toInstant();
		return repo.unread(userId, since);
	}

	/** 공지사항을 열었음 — 그때까지 게시된 공지는 새 글에서 빠짐 */
	@Transactional
	public void seen(UUID userId) {
		repo.markSeen(userId, Instant.now());
	}

	/** 상단 띠 공지 — 없으면 404 (프론트가 null 로 바꿈) */
	@Transactional(readOnly = true)
	public Notice pinned() {
		return repo.pinned().map(this::notice).orElseThrow(ApiException::notFound);
	}

	// ─────────── 바꾸기 ───────────

	private Row lock(UUID id) {
		return repo.lock(id).orElseThrow(ApiException::notFound);
	}

	private static AdminNotice admin(Row n) {
		return new AdminNotice(n.id().toString(), n.kind(), n.title(), n.body(), n.pinned(), local(n.startAt()),
				local(n.endAt()), n.status(), n.mail(), n.dm(), n.audience(), n.sentAt(), n.updatedAt());
	}

	private Notice notice(Row n) {
		List<InfoRow> info = json.readValue(n.infoJson(), INFO);
		Instant published = n.publishedAt() != null ? n.publishedAt() : n.updatedAt();
		return new Notice(n.id().toString(), n.kind(), n.title(), n.summary(), n.body(), info.isEmpty() ? null : info,
				n.pinned(), published.atZone(BannerService.ZONE).toLocalDate().toString(), n.updatedAt());
	}

	private static Fields fields(NoticeInput in) {
		Instant start = instant(in.start());
		Instant end = instant(in.end());
		if (start != null && end != null && !start.isBefore(end)) {
			throw invalid("끝 시각은 시작 시각보다 뒤여야 합니다");
		}
		return new Fields(in.kind() == null ? "UPDATE" : in.kind(), trim(in.title()), in.body() == null ? "" : in.body(),
				in.pinned(), start, end, in.mail(), in.dm(), in.audience() == null ? "ALL" : in.audience());
	}

	/** "2026-10-05T10:00" (한국 시각) → Instant, "" → null */
	private static Instant instant(String v) {
		if (v == null || v.isBlank()) {
			return null;
		}
		try {
			return LocalDateTime.parse(v.strip(), LOCAL).atZone(BannerService.ZONE).toInstant();
		}
		catch (DateTimeParseException e) {
			throw invalid("시각을 확인해 주세요");
		}
	}

	private static String local(Instant i) {
		return i == null ? "" : i.atZone(BannerService.ZONE).toLocalDateTime().format(LOCAL);
	}

	private static Entry entry(String action, UUID id, String title, String note) {
		return new Entry(action, Category.SITE, Tone.banner, "NOTICE", id.toString(),
				"공지 · " + (title.isEmpty() ? "제목 없음" : title), note, "notices");
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static String trim(String v) {
		return v == null ? "" : v.strip();
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
