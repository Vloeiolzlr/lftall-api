package com.lftall.report;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.report.ReportDtos.MyReportStatus;
import com.lftall.report.ReportDtos.ReportBody;
import com.lftall.report.ReportDtos.Snapshot;
import com.lftall.report.ReportRepository.CaseRow;
import com.lftall.report.ReportRepository.Target;
import com.lftall.report.ReportRules.Kind;

import tools.jackson.databind.json.JsonMapper;

/**
 * 사용자 신고 (2026-10-13 결정, #41). 선수 · 구단 계정 둘 다, 관리자는 404
 * - 대상이 없거나 남에게 안 보이면(숨김 · 마감된 모집 글 …) 404, 내 것(내 공고 · 프로필 · 구단 · 내 클랜 모집 글)은 400
 * - 사유는 종류별 목록 안에서만, 기타면 내용 5자 이상
 * - 같은 대상 신고는 미처리 묶음 하나로 모임 (사본 · 자동 감지는 첫 신고 때). 같은 묶음에 또 신고하면 409 ALREADY_REPORTED,
 *   묶음이 처리되면 다시 신고 가능 (V15)
 */
@Service
public class ReportService {

	private final ReportRepository repo;
	private final JsonMapper json;

	public ReportService(ReportRepository repo, JsonMapper json) {
		this.repo = repo;
		this.json = json;
	}

	/** GET /api/reports/mine — 미처리 묶음에 내 신고가 있는지 */
	@Transactional(readOnly = true)
	public MyReportStatus mine(AuthSession me, String kind, String targetId) {
		UUID user = reporter(me);
		Kind k = kind(kind);
		UUID id = uuidOrNull(targetId);
		return new MyReportStatus(id != null && repo.reportedOpen(k, id, user));
	}

	/** POST /api/reports */
	@Transactional
	public void submit(AuthSession me, ReportBody body) {
		UUID user = reporter(me);
		Kind kind = kind(body.kind());
		String reason = body.reason().trim();
		String text = body.text() == null || body.text().isBlank() ? null : body.text().trim();
		if (!ReportRules.validReason(kind, reason)) {
			throw invalid("신고 사유를 목록에서 골라 주세요");
		}
		if (ReportRules.OTHER.equals(reason) && (text == null || text.length() < ReportRules.OTHER_MIN_TEXT)) {
			throw invalid("기타를 고르셨다면 내용을 5자 이상 적어 주세요");
		}
		UUID targetId = uuidOrNull(body.targetId());
		Target t = targetId == null ? null : repo.target(kind, targetId).orElse(null);
		if (t == null) {
			throw ApiException.notFound();
		}
		if (user.equals(t.ownerUserId()) || (t.clanId() != null && repo.clanMember(t.clanId(), user))) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "CANNOT_REPORT_OWN", "내 콘텐츠는 신고할 수 없습니다");
		}
		if (!t.visible()) {
			throw ApiException.notFound();
		}
		// 편집기 글은 태그를 뺀 보이는 글로 검사 · 사본 (#136)
		String content = RichText.plain(t.body());
		var flagged = ReportRules.flags(t.label() + "\n" + content);
		String snapshot = json.writeValueAsString(new Snapshot(t.tags(), content));
		CaseRow c = repo.openCase(kind, targetId, snapshot, flagged);
		if (!repo.addReport(c.id(), kind, targetId, user, reason, text)) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_REPORTED", "이미 신고한 대상입니다");
		}
		repo.refreshUrgent(c.id(), c.flagged());
	}

	private static UUID reporter(AuthSession me) {
		if (me == null) {
			throw ApiException.unauthorized();
		}
		if (me.role() == User.Role.ADMIN) {
			throw ApiException.notFound();
		}
		return me.userId();
	}

	private static Kind kind(String value) {
		return Kind.parse(value).orElseThrow(() -> invalid("kind 는 공고 · 프로필 · 구단 · 모집 중 하나입니다"));
	}

	private static UUID uuidOrNull(String id) {
		try {
			return id == null ? null : UUID.fromString(id.trim());
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

}
