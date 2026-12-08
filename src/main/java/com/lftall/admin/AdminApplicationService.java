package com.lftall.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminApplicationDtos.AdminApplication;
import com.lftall.admin.AdminApplicationDtos.AdminApplicationDetail;
import com.lftall.admin.AdminApplicationRepository.Row;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.application.ApplicationService.Snapshot;
import com.lftall.application.ApplyQuestions.StoredAnswer;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.upload.UploadService;

import tools.jackson.databind.json.JsonMapper;

/**
 * 관리자 지원 내역 (2026-12-08 결정, #175) — 모든 관리자 (SUPER · OPERATOR)
 * - 전체 목록(#177): ?q= 닉네임 · 공고 제목 · 구단 이름, ?status= REVIEW · HOLD · PASS · FAIL · CANCELED, 200건
 * - 회원별 · 공고별 목록: 취소한 지원 포함, 최근 지원순 500건. 목록 조회는 처리 기록에 안 남김
 * - 지원서 상세(답 · 구단 메모)와 첨부 파일을 열면 처리 기록에 한 줄씩 ("지원서 열람" · "지원서 첨부 열람")
 * - 첨부 파일은 지원서 FILE 답에 든 것만 열림 (아니면 404). 동의 시점과 상관없이 예전 지원서도 보임 (사용자 결정)
 */
@Service
public class AdminApplicationService {

	static final String ADMIN_FILE_PATH = "/api/admin/applications/files/";

	private final AdminApplicationRepository repo;
	private final UploadService uploads;
	private final AuditLog audit;
	private final JsonMapper json;
	private final String apiUrl;

	public AdminApplicationService(AdminApplicationRepository repo, UploadService uploads, AuditLog audit,
			JsonMapper json, @Value("${lftall.api-url}") String apiUrl) {
		this.repo = repo;
		this.uploads = uploads;
		this.audit = audit;
		this.json = json;
		this.apiUrl = apiUrl.replaceAll("/+$", "");
	}

	/** GET /api/admin/members/{id}/applications — 없는 회원 404 */
	@Transactional(readOnly = true)
	public List<AdminApplication> byMember(String memberId) {
		UUID id = uuid(memberId);
		if (!repo.memberExists(id)) {
			throw ApiException.notFound();
		}
		return repo.byMember(id).stream().map(this::item).toList();
	}

	/** GET /api/admin/postings/{id}/applications — 없는 공고 404 (숨긴 공고도 됨) */
	@Transactional(readOnly = true)
	public List<AdminApplication> byPosting(String postingId) {
		UUID id = uuid(postingId);
		if (!repo.postingExists(id)) {
			throw ApiException.notFound();
		}
		return repo.byPosting(id).stream().map(this::item).toList();
	}

	/** GET /api/admin/applications?q=&status= (#177) — 전체 지원, 최근 지원순 200건. 틀린 값 400 VALIDATION_FAILED */
	@Transactional(readOnly = true)
	public List<AdminApplication> search(String q, String status) {
		String query = q == null || q.isBlank() ? null : q.strip();
		if (query != null && query.length() > 100) {
			throw invalid("검색어는 100자까지입니다");
		}
		String st = status == null || status.isBlank() ? null : status.strip().toUpperCase(java.util.Locale.ROOT);
		if (st != null && !List.of("REVIEW", "HOLD", "PASS", "FAIL", "CANCELED").contains(st)) {
			throw invalid("status 는 REVIEW · HOLD · PASS · FAIL · CANCELED 중 하나입니다");
		}
		return repo.search(query, st).stream().map(this::item).toList();
	}

	/** GET /api/admin/applications/{id} — 열람 기록을 같은 트랜잭션에 남김 */
	@Transactional
	public AdminApplicationDetail detail(Admin admin, String applicationId, String ip) {
		Row r = repo.find(uuid(applicationId)).orElseThrow(ApiException::notFound);
		AdminApplication item = item(r);
		audit.write(admin, viewed("지원서 열람", r, item), ip);
		return new AdminApplicationDetail(item, answers(r), r.answersPurgedAt(), r.memo());
	}

	/** GET /api/admin/applications/files/{id} — 5분짜리 서명 URL. 지원서에 없는 파일이면 404 */
	@Transactional
	public String file(Admin admin, String uploadId, String ip) {
		UUID id = uuid(uploadId);
		Row r = repo.findByApplyFile(uploads.applyFileUrl(id)).orElseThrow(ApiException::notFound);
		String url = uploads.applyFileSignedUrl(id);
		audit.write(admin, viewed("지원서 첨부 열람", r, item(r)), ip);
		return url;
	}

	// ─────────── 안쪽 ───────────

	private AdminApplication item(Row r) {
		Snapshot s = json.readValue(r.snapshotJson(), Snapshot.class);
		return new AdminApplication(r.id().toString(), r.postingId().toString(), r.postingTitle(),
				r.orgId().toString(), r.orgName(), r.memberId().toString(), s.playerId(), s.nickname(),
				s.game() == null ? null : Game.valueOf(s.game()).label(), s.appliedPosition(), r.appliedAt(),
				r.status(), r.canceledAt(), r.message(), r.orgViewedAt());
	}

	/** 저장된 답 → 파일 주소만 관리자용으로 바꿈 */
	private List<StoredAnswer> answers(Row r) {
		if (r.answersJson() == null) {
			return null;
		}
		List<StoredAnswer> out = new ArrayList<>();
		for (StoredAnswer a : json.readValue(r.answersJson(), StoredAnswer[].class)) {
			if (!"FILE".equals(a.type()) || a.values() == null) {
				out.add(a);
				continue;
			}
			List<String> urls = a.values().stream()
					.map(v -> uploads.applyFileId(v).map(id -> apiUrl + ADMIN_FILE_PATH + id).orElse(v))
					.toList();
			out.add(new StoredAnswer(a.questionId(), a.type(), a.title(), a.value(), urls));
		}
		return out;
	}

	private static Entry viewed(String action, Row r, AdminApplication item) {
		return new Entry(action, Category.CONTENT, Tone.banner, "APPLICATION", r.id().toString(),
				"지원서 · " + item.nickname() + " → " + r.postingTitle(), "구단 · " + r.orgName(), "members");
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException | NullPointerException e) {
			throw ApiException.notFound();
		}
	}

}
