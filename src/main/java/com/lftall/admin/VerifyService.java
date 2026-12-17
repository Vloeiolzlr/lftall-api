package com.lftall.admin;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminDtos.Fact;
import com.lftall.admin.AdminDtos.RejectBody;
import com.lftall.admin.AdminDtos.VerifyDoc;
import com.lftall.admin.AdminDtos.VerifyRequest;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.VerifyRepository.Doc;
import com.lftall.admin.VerifyRepository.Row;
import com.lftall.admin.VerifyRepository.Target;
import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Level;
import com.lftall.common.Codes.Region;
import com.lftall.common.Enums;
import com.lftall.common.ReviewStatus;
import com.lftall.common.error.ApiException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 구단 인증 심사 (2026-10-12 결정, #37). SUPER · OPERATOR 둘 다.
 * - 목록: ?status= 로 거르기 (없으면 전체), 최신 제출순. 시간은 ISO, history 는 관리자 시간대 날짜
 * - 승인: 인증 배지 + 구단 알림(NOTICE) + 처리 기록. 반려: 사유 · 재제출 허용 저장, 이미 있던 배지는 그대로 (3단계 결정)
 * - 이미 처리된 신청 → 409 ALREADY_DECIDED
 */
@Service
public class VerifyService {

	private static final DateTimeFormatter HISTORY_DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd", Locale.KOREA);
	private static final TypeReference<List<Fact>> FACTS = new TypeReference<>() {
	};

	private final VerifyRepository repo;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;
	private final String docUrlPrefix;

	public VerifyService(VerifyRepository repo, AuditLog audit, ApplicationEventPublisher events, JsonMapper json,
			@Value("${lftall.api-url}") String apiUrl) {
		this.repo = repo;
		this.audit = audit;
		this.events = events;
		this.json = json;
		this.docUrlPrefix = apiUrl.replaceAll("/+$", "") + "/api/admin/uploads/";
	}

	@Transactional(readOnly = true)
	public List<VerifyRequest> list(Admin admin, String status) {
		String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
		if (s != null && Enums.of(ReviewStatus.class, s) == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "status 는 PENDING · APPROVED · REJECTED 중 하나입니다");
		}
		List<Row> rows = repo.list(s);
		Map<UUID, List<Doc>> docs = repo.docs(rows.stream().map(Row::id).toList()).stream()
				.collect(Collectors.groupingBy(Doc::verificationId));
		ZoneId zone = zone(repo.timezone(admin.userId()));
		return rows.stream().map(r -> map(r, docs.getOrDefault(r.id(), List.of()), zone)).toList();
	}

	@Transactional
	public void approve(Admin admin, UUID id, String memo, String ip) {
		Target t = pending(id);
		String note = memo == null || memo.isBlank() ? null : memo.trim();
		repo.approve(t.id(), admin.id(), note);
		repo.markOrgVerified(t.orgId());
		audit.write(admin, new Entry("승인", Category.REVIEW, Tone.approve, "ORG_VERIFICATION", t.id().toString(),
				"구단 인증 · " + t.orgName(), note, "verify"), ip);
		events.publishEvent(new AdminEvents.OrgVerificationDecided(t.ownerUserId(), true, null, admin.userId()));
	}

	@Transactional
	public void reject(Admin admin, UUID id, RejectBody body, String ip) {
		Target t = pending(id);
		List<String> reasons = body.reasons().stream().map(String::trim).distinct().toList();
		String note = String.join(" · ", reasons) + (body.allowResubmit() ? " · 재제출 가능" : "");
		repo.reject(t.id(), admin.id(), note, reasons, body.allowResubmit());
		audit.write(admin, new Entry("반려", Category.REVIEW, Tone.reject, "ORG_VERIFICATION", t.id().toString(),
				"구단 인증 · " + t.orgName(), note, "verify"), ip);
		events.publishEvent(new AdminEvents.OrgVerificationDecided(
				t.ownerUserId(), false, body.message().trim(), admin.userId()));
	}

	private Target pending(UUID id) {
		Target t = repo.lock(id).orElseThrow(ApiException::notFound);
		if (t.status() != ReviewStatus.PENDING) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_DECIDED", "이미 처리된 인증 신청입니다");
		}
		return t;
	}

	// ─────────── 응답 모양 ───────────

	private VerifyRequest map(Row r, List<Doc> docs, ZoneId zone) {
		String history = null;
		if (r.prevDecidedAt() != null) {
			history = HISTORY_DATE.format(r.prevDecidedAt().atZone(zone)) + " 반려"
					+ (r.prevReasons().isEmpty() ? "" : " · " + String.join(" · ", r.prevReasons()))
					+ (r.prevDeciderName() == null ? "" : " (" + AdminRepository.Admin.actorName(r.prevDeciderLevel(), r.prevDeciderName()) + ")");
		}
		return new VerifyRequest(r.id().toString(), r.orgId().toString(), initials(r.orgName()), r.orgName(),
				r.games().isEmpty() ? "" : Game.valueOf(r.games().getFirst()).label(),
				Level.labelOf(r.level()),
				r.region() == null ? "" : Region.valueOf(r.region()).label(),
				r.submittedAt(), r.applicantEmail(), r.status(), r.resubmit() ? Boolean.TRUE : null, history,
				json.readValue(r.factsJson(), FACTS), docs.stream().map(this::doc).toList(),
				r.deciderName() == null ? null : AdminRepository.Admin.actorName(r.deciderLevel(), r.deciderName()),
				r.decidedAt(), r.decisionNote());
	}

	private VerifyDoc doc(Doc d) {
		String ext = switch (d.contentType()) {
			case "application/pdf" -> "PDF";
			case "image/png" -> "PNG";
			case "image/jpeg" -> "JPG";
			case "image/webp" -> "WEBP";
			default -> "PDF";
		};
		return new VerifyDoc(d.docId().toString(), d.type(), d.type() + "." + ext.toLowerCase(Locale.ROOT), ext,
				d.pages(), sizeLabel(d.sizeBytes()), docUrlPrefix + d.uploadId());
	}

	/** 640KB · 1.2MB */
	static String sizeLabel(long bytes) {
		if (bytes < 1024 * 1024) {
			return Math.max(1, Math.round(bytes / 1024.0)) + "KB";
		}
		return String.format(Locale.ROOT, "%.1fMB", bytes / (1024.0 * 1024));
	}

	/** 목록 아바타 글자: 단어가 여럿이면 앞글자들(최대 3), 하나면 앞 3글자 — Busan Barrier → BB, Spark → SPA */
	static String initials(String name) {
		String[] words = name.trim().split("\\s+");
		String out = words.length > 1
				? java.util.Arrays.stream(words).limit(3).map(w -> w.substring(0, 1)).collect(Collectors.joining())
				: words[0].substring(0, Math.min(3, words[0].length()));
		return out.toUpperCase(Locale.ROOT);
	}

	private static ZoneId zone(String tz) {
		try {
			return ZoneId.of(tz);
		}
		catch (RuntimeException e) {
			return ZoneId.of("Asia/Seoul");
		}
	}

}
