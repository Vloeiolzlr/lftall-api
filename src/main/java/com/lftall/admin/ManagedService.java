package com.lftall.admin;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.admin.AdminRepository.Admin;
import com.lftall.admin.AuditLog.Category;
import com.lftall.admin.AuditLog.Entry;
import com.lftall.admin.AuditLog.Tone;
import com.lftall.admin.ManagedDtos.HandedOver;
import com.lftall.admin.ManagedDtos.HandoverBody;
import com.lftall.admin.ManagedDtos.ManagedOrg;
import com.lftall.admin.ManagedDtos.ManagedPostingBody;
import com.lftall.admin.ManagedDtos.ManagedPostingRow;
import com.lftall.admin.ManagedRepository.ManagedOrgRef;
import com.lftall.admin.ManagedRepository.OrgAccount;
import com.lftall.admin.ManagedRepository.PostingRow;
import com.lftall.common.error.ApiException;
import com.lftall.org.OrgDtos;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.org.OrgService;
import com.lftall.posting.PostingDtos.ManagedExtra;
import com.lftall.posting.PostingDtos.ManagedPosting;
import com.lftall.posting.PostingDtos.Saved;
import com.lftall.posting.PostingService;

/**
 * 미가입 팀 공고 대신 올리기 (#110, 2026-10-22 결정 — /proxy-posting 1~7 모두 A). SUPER · OPERATOR 둘 다
 * - 팀에게 허락받은 경우만 올림 (운영 규칙) → 공고마다 허락 메모 필수, 관리자만 봄
 * - 구단 만들기 · 고치기: 구단 폼과 같은 검사, 연락처 없이 공개 links 만. 공고: 공고 폼 + 지원 링크 · 원문 링크 · 허락 메모
 * - 숨김 · 해제 · 마감 · 삭제는 공고 관리(PostingAdminService) 그대로 (대신 만든 구단은 알림 받을 사람이 없음)
 * - 넘겨주기: 팀이 구단으로 가입 · 구단 정보 등록 후 요청 → 공고를 그 구단으로 옮기고(사이트 안 지원으로) 대신 만든 구단은 지움.
 *   자동 연결은 안 함 (사칭 위험). 회원 없음 404 ACCOUNT_NOT_FOUND, 구단 계정 아님 409 NOT_ORG_ACCOUNT,
 *   활동 중 아님 409 ACCOUNT_NOT_ACTIVE, 구단 정보 미등록 409 ORG_NOT_REGISTERED
 * - 모두 처리 기록 (바로가기 postings, 넘겨주기는 members)
 */
@Service
public class ManagedService {

	private final ManagedRepository repo;
	private final OrgService orgs;
	private final PostingService postings;
	private final AuditLog audit;

	public ManagedService(ManagedRepository repo, OrgService orgs, PostingService postings, AuditLog audit) {
		this.repo = repo;
		this.orgs = orgs;
		this.postings = postings;
		this.audit = audit;
	}

	/** GET /api/admin/managed-orgs — 대신 만든 구단 전부 (최근 만든 순) + 각 공고 */
	@Transactional(readOnly = true)
	public List<ManagedOrg> list() {
		List<OrgProfile> list = orgs.managedList();
		Map<String, List<ManagedPostingRow>> byOrg = repo
				.postings(list.stream().map(o -> UUID.fromString(o.orgId())).toList()).stream()
				.collect(Collectors.groupingBy(r -> r.orgId().toString(),
						Collectors.mapping(ManagedService::row, Collectors.toList())));
		return list.stream().map(o -> new ManagedOrg(o, byOrg.getOrDefault(o.orgId(), List.of()))).toList();
	}

	@Transactional
	public OrgDtos.Saved createOrg(Admin admin, OrgForm form, String ip) {
		String id = orgs.managedCreate(form, admin.userId());
		audit.write(admin, orgEntry("대신 만들기", id, form.name().strip(), null), ip);
		return new OrgDtos.Saved(id);
	}

	@Transactional
	public OrgProfile updateOrg(Admin admin, UUID id, OrgForm form, String ip) {
		OrgProfile o = orgs.managedUpdate(id, form, admin.userId());
		audit.write(admin, orgEntry("대신 만든 구단 수정", o.orgId(), o.name(), null), ip);
		return o;
	}

	@Transactional
	public Saved createPosting(Admin admin, UUID orgId, ManagedPostingBody body, String ip) {
		Saved s = postings.createManaged(orgId, form(body).posting(), extra(body), admin.userId());
		audit.write(admin, postingEntry("대신 올리기", s.postingId(), body), ip);
		return s;
	}

	@Transactional
	public Saved updatePosting(Admin admin, UUID id, ManagedPostingBody body, String ip) {
		Saved s = postings.updateManaged(id, form(body).posting(), extra(body), admin.userId());
		audit.write(admin, postingEntry("대신 올린 공고 수정", s.postingId(), body), ip);
		return s;
	}

	@Transactional(readOnly = true)
	public ManagedPosting posting(UUID id) {
		return postings.managedDetail(id);
	}

	@Transactional
	public HandedOver handover(Admin admin, UUID orgId, HandoverBody body, String ip) {
		ManagedOrgRef from = repo.lockManaged(orgId).orElseThrow(ApiException::notFound);
		OrgAccount to = repo.findAccount(body.email().strip()).orElseThrow(() -> new ApiException(
				HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "그 이메일로 가입한 회원이 없습니다"));
		if (!"ORG".equals(to.role()) || to.orgId() == null) {
			throw new ApiException(HttpStatus.CONFLICT, "NOT_ORG_ACCOUNT", "구단 계정에만 넘겨줄 수 있습니다");
		}
		if (!"ACTIVE".equals(to.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_NOT_ACTIVE", "활동 중인 구단 계정에만 넘겨줄 수 있습니다");
		}
		if (!to.registered()) {
			throw new ApiException(HttpStatus.CONFLICT, "ORG_NOT_REGISTERED", "그 구단이 구단 정보를 먼저 등록해야 넘겨받을 수 있습니다");
		}
		int moved = repo.moveAll(from.id(), to.orgId(), to.discord(), to.email());
		repo.deleteOrg(from.id());
		String memo = body.memo() == null || body.memo().isBlank() ? null : body.memo().strip();
		audit.write(admin, new Entry("넘겨주기", Category.CONTENT, Tone.approve, "ORG", to.orgId().toString(),
				"구단 · " + from.name() + " → " + to.orgName(), join("공고 " + moved + "건", memo), "members"), ip);
		return new HandedOver(to.orgId().toString(), moved);
	}

	// ─────────── 안쪽 ───────────

	private static ManagedPostingBody form(ManagedPostingBody body) {
		if (body == null || body.posting() == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "공고 내용(posting)을 보내 주세요");
		}
		return body;
	}

	private static ManagedExtra extra(ManagedPostingBody body) {
		return new ManagedExtra(body.externalApplyUrl(), body.sourceUrl(), body.permissionNote());
	}

	private static ManagedPostingRow row(PostingRow r) {
		return new ManagedPostingRow(r.id().toString(), r.title(), r.hidden() ? "HIDDEN" : r.status(),
				r.externalApplyUrl(), r.sourceUrl(), r.permissionNote(), r.createdAt());
	}

	/** 처리 기록 — "구단 · Busan Barrier (미가입)" */
	private static Entry orgEntry(String action, String orgId, String name, String note) {
		return new Entry(action, Category.CONTENT, Tone.approve, "ORG", orgId, "구단 · " + name + " (미가입)", note,
				"postings");
	}

	/** 처리 기록 — "공고 · 제목", 메모 = 허락 메모 */
	private static Entry postingEntry(String action, String postingId, ManagedPostingBody body) {
		return new Entry(action, Category.CONTENT, Tone.approve, "POSTING", postingId,
				"공고 · " + body.posting().title().strip(), body.permissionNote().strip(), "postings");
	}

	/** null · 빈 값을 빼고 " · " 로 이음 */
	private static String join(String... parts) {
		String s = Stream.of(parts).filter(p -> p != null && !p.isBlank()).collect(Collectors.joining(" · "));
		return s.isEmpty() ? null : s;
	}

}
