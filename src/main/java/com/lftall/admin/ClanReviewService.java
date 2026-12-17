package com.lftall.admin;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminDtos.ClanApplication;
import com.lftall.admin.AdminDtos.ClanDiscord;
import com.lftall.admin.AdminDtos.RejectBody;
import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.ClanReviewRepository.Row;
import com.lftall.admin.ClanReviewRepository.Target;
import com.lftall.clan.ClanDtos.DiscordServerCheck;
import com.lftall.clan.ClanReviewKind;
import com.lftall.common.Enums;
import com.lftall.common.ReviewStatus;
import com.lftall.common.error.ApiException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 클랜 심사 (2026-10-13 결정, #39). SUPER · OPERATOR 둘 다. {id} = clanId (프론트가 clanId 를 넘김)
 * - 목록: ?status= 로 거르기 (없으면 전체), 최신 신청순. 비슷한 이름 = 인증 구단 · 인증 클랜 최대 5개
 * - 승인: 새 클랜 → 인증 클랜 · 팀 운영 · 레이팅 1,000 · 배치 중(2부). 팀 추가 → 대기 팀만 운영
 * - 반려: 새 클랜 → REJECTED + 클랜원 · 명단 지움 (바로 다시 신청 가능). allowResubmit=false 면 그 디스코드 서버는
 *   다시 못 씀 (ClanService 가 clan_reviews 를 보고 막음). 팀 추가 → 대기 팀 · 명단만 지움
 * - 클랜장 알림: 스위치 무시 사이트 + DM + 이메일. 처리 기록 남김. 대기 중 심사가 없으면 409 ALREADY_DECIDED
 */
@Service
public class ClanReviewService {

	private static final TypeReference<List<Map<String, Object>>> TEAMS = new TypeReference<>() {
	};

	private final ClanReviewRepository repo;
	private final AuditLog audit;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;

	public ClanReviewService(ClanReviewRepository repo, AuditLog audit,
			ApplicationEventPublisher events, JsonMapper json) {
		this.repo = repo;
		this.audit = audit;
		this.events = events;
		this.json = json;
	}

	@Transactional(readOnly = true)
	public List<ClanApplication> list(String status) {
		String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
		if (s != null && Enums.of(ReviewStatus.class, s) == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "status 는 PENDING · APPROVED · REJECTED 중 하나입니다");
		}
		return repo.list(s).stream().map(this::map).toList();
	}

	@Transactional
	public void approve(Admin admin, UUID clanId, String memo, String ip) {
		Target t = pending(clanId);
		String note = memo == null || memo.isBlank() ? null : memo.trim();
		boolean addTeam = t.kind() == ClanReviewKind.ADD_TEAM;
		if (!addTeam) {
			repo.approveClan(t.clanId());
		}
		repo.activateTeams(t.clanId());
		repo.decide(t.reviewId(), ReviewStatus.APPROVED, admin.id(), note, null, null);
		audit.write(admin, new Entry("승인", Category.REVIEW, Tone.approve, "CLAN", t.clanId().toString(),
				label(t), note, null), ip); // 바로가기 칸(AuditEntry.link)에 클랜 심사가 없어서 비움
		events.publishEvent(new AdminEvents.ClanReviewDecided(
				t.leaderUserId(), t.clanId(), t.tag(), t.name(), addTeam, true, null,
				admin.userId()));
	}

	@Transactional
	public void reject(Admin admin, UUID clanId, RejectBody body, String ip) {
		Target t = pending(clanId);
		List<String> reasons = body.reasons().stream().map(String::trim).distinct().toList();
		String note = String.join(" · ", reasons) + (body.allowResubmit() ? " · 재신청 가능" : " · 재신청 불가");
		boolean addTeam = t.kind() == ClanReviewKind.ADD_TEAM;
		if (addTeam) {
			repo.dropPendingTeams(t.clanId());
		}
		else {
			repo.rejectClan(t.clanId());
		}
		repo.decide(t.reviewId(), ReviewStatus.REJECTED, admin.id(), note, reasons, body.allowResubmit());
		audit.write(admin, new Entry("반려", Category.REVIEW, Tone.reject, "CLAN", t.clanId().toString(),
				label(t), note, null), ip); // 바로가기 칸(AuditEntry.link)에 클랜 심사가 없어서 비움
		events.publishEvent(new AdminEvents.ClanReviewDecided(
				t.leaderUserId(), t.clanId(), t.tag(), t.name(), addTeam, false,
				body.message().trim(), admin.userId()));
	}

	private Target pending(UUID clanId) {
		return repo.lockPending(clanId).orElseThrow(() -> repo.clanExists(clanId)
				? new ApiException(HttpStatus.CONFLICT, "ALREADY_DECIDED", "이미 처리된 클랜 신청입니다")
				: ApiException.notFound());
	}

	/** 처리 기록 대상 — "클랜 · [BSB] Busan Barrier" / "클랜 팀 추가 · [BSB] Busan Barrier" */
	private static String label(Target t) {
		return (t.kind() == ClanReviewKind.ADD_TEAM ? "클랜 팀 추가 · [" : "클랜 · [") + t.tag() + "] " + t.name();
	}

	// ─────────── 응답 모양 ───────────

	private ClanApplication map(Row r) {
		DiscordServerCheck c = json.readValue(r.checkJson(), DiscordServerCheck.class);
		String nickname = r.applicantNickname() == null ? "" : r.applicantNickname();
		var discord = new ClanDiscord(c.name(), c.serverId(), nickname + " (관리자)", c.members(), c.createdAt(),
				c.recentActivity(), r.submittedAt(), c.isNew());
		String decision = null;
		if (r.decidedAt() != null) {
			String actor = r.deciderName() == null ? null : AdminRepository.Admin.actorName(r.deciderLevel(), r.deciderName());
			decision = actor == null ? r.decision()
					: r.decision() == null || r.decision().isBlank() ? actor : actor + " · " + r.decision();
		}
		return new ClanApplication(r.clanId().toString(), r.tag(), r.name(), r.kind().name(), json.readValue(r.teamsJson(), TEAMS),
				r.intro(), nickname + " · " + r.applicantEmail(), r.submittedAt(), r.status(), discord,
				repo.similar(r.clanId(), r.name()), r.decidedAt(), decision);
	}

}
