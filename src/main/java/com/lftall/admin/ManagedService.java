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
import com.lftall.admin.ManagedDtos.ClanHandedOver;
import com.lftall.admin.ManagedDtos.ClanHandoverBody;
import com.lftall.admin.ManagedDtos.HandedOver;
import com.lftall.admin.ManagedDtos.HandoverBody;
import com.lftall.admin.ManagedDtos.ManagedClan;
import com.lftall.admin.ManagedDtos.ManagedOrg;
import com.lftall.admin.ManagedDtos.ManagedPostingBody;
import com.lftall.admin.ManagedDtos.ManagedPostingRow;
import com.lftall.admin.ManagedDtos.ManagedRecruitBody;
import com.lftall.admin.ManagedDtos.ManagedRecruitRow;
import com.lftall.admin.ManagedRepository.ManagedClanRef;
import com.lftall.admin.ManagedRepository.ManagedOrgRef;
import com.lftall.admin.ManagedRepository.OrgAccount;
import com.lftall.admin.ManagedRepository.PostingRow;
import com.lftall.admin.ManagedRepository.RecruitRow;
import com.lftall.admin.ManagedRepository.TargetClan;
import com.lftall.clan.ClanDtos.ClanProfile;
import com.lftall.clan.ClanDtos.ManagedClanForm;
import com.lftall.clan.ClanService;
import com.lftall.clan.RecruitDtos.ManagedRecruit;
import com.lftall.clan.RecruitService;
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
 *
 * 미가입 클랜 모집 글 대신 올리기 (#112, 2026-10-22 결정 — /clan-proxy 1~8 모두 A)
 * - 클랜 만들기 · 고치기: 이름 · 태그 · 소개 · 게임(서버) · 가입 링크만 (ClanService). 모집 글: 모집 글 폼 + 원문 링크 · 허락 메모
 *   (RecruitService). 마감 · 삭제도 여기서 (클랜장이 없어서), 숨김은 신고 처리 그대로
 * - 넘겨주기: 클랜이 평소처럼 등록 · 승인된 뒤 요청 → 태그로 그 클랜을 찾아 모집 글을 옮기고(작성자 = 클랜장) 대신 만든 클랜은 지움.
 *   그 클랜에 게시 중 글이 있으면 옮기는 게시 중 글은 마감으로. 없음 404 CLAN_NOT_FOUND, 심사 중 409 CLAN_NOT_APPROVED
 * - 모두 처리 기록 (바로가기 managed)
 */
@Service
public class ManagedService {

	private final ManagedRepository repo;
	private final OrgService orgs;
	private final PostingService postings;
	private final ClanService clans;
	private final RecruitService recruits;
	private final AuditLog audit;

	public ManagedService(ManagedRepository repo, OrgService orgs, PostingService postings, ClanService clans,
			RecruitService recruits, AuditLog audit) {
		this.repo = repo;
		this.orgs = orgs;
		this.postings = postings;
		this.clans = clans;
		this.recruits = recruits;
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

	// ─────────── 클랜 (#112) ───────────

	/** GET /api/admin/managed-clans — 대신 만든 클랜 전부 (최근 만든 순) + 각 모집 글 */
	@Transactional(readOnly = true)
	public List<ManagedClan> clans() {
		List<ClanProfile> list = clans.managedList();
		Map<String, List<ManagedRecruitRow>> byClan = repo
				.recruits(list.stream().map(c -> UUID.fromString(c.clanId())).toList()).stream()
				.collect(Collectors.groupingBy(r -> r.clanId().toString(),
						Collectors.mapping(ManagedService::row, Collectors.toList())));
		return list.stream().map(c -> new ManagedClan(c, byClan.getOrDefault(c.clanId(), List.of()))).toList();
	}

	@Transactional
	public String createClan(Admin admin, ManagedClanForm form, String ip) {
		String id = clans.managedCreate(form, admin.userId());
		audit.write(admin, clanEntry("대신 만들기", id, form.tag().strip(), form.name().strip(), null), ip);
		return id;
	}

	@Transactional
	public ClanProfile updateClan(Admin admin, UUID id, ManagedClanForm form, String ip) {
		ClanProfile c = clans.managedUpdate(id, form, admin.userId());
		audit.write(admin, clanEntry("대신 만든 클랜 수정", c.clanId(), c.tag(), c.name(), null), ip);
		return c;
	}

	@Transactional
	public String createRecruit(Admin admin, UUID clanId, ManagedRecruitBody body, String ip) {
		ManagedRecruitBody b = form(body);
		String id = recruits.saveManaged(clanId, null, b.recruit(), b.sourceUrl(), b.permissionNote(),
				admin.userId());
		audit.write(admin, recruitEntry("대신 올리기", id, b.recruit().title(), b.permissionNote()), ip);
		return id;
	}

	@Transactional
	public String updateRecruit(Admin admin, UUID id, ManagedRecruitBody body, String ip) {
		ManagedRecruitBody b = form(body);
		recruits.saveManaged(null, id, b.recruit(), b.sourceUrl(), b.permissionNote(), admin.userId());
		audit.write(admin, recruitEntry("대신 올린 모집 글 수정", id.toString(), b.recruit().title(),
				b.permissionNote()), ip);
		return id.toString();
	}

	@Transactional(readOnly = true)
	public ManagedRecruit recruit(UUID id) {
		return recruits.managedDetail(id);
	}

	@Transactional
	public void closeRecruit(Admin admin, UUID id, String ip) {
		String title = recruits.closeManaged(id);
		audit.write(admin, recruitEntry("대신 올린 모집 글 마감", id.toString(), title, null), ip);
	}

	@Transactional
	public void deleteRecruit(Admin admin, UUID id, String ip) {
		String title = recruits.deleteManaged(id);
		audit.write(admin, recruitEntry("대신 올린 모집 글 삭제", id.toString(), title, null), ip);
	}

	@Transactional
	public ClanHandedOver handoverClan(Admin admin, UUID clanId, ClanHandoverBody body, String ip) {
		ManagedClanRef from = repo.lockManagedClan(clanId).orElseThrow(ApiException::notFound);
		TargetClan to = repo.lockTargetClan(body.clanTag().strip()).orElseThrow(() -> new ApiException(
				HttpStatus.NOT_FOUND, "CLAN_NOT_FOUND", "그 태그로 가입한 클랜이 없습니다"));
		if (!"APPROVED".equals(to.status())) {
			throw new ApiException(HttpStatus.CONFLICT, "CLAN_NOT_APPROVED", "그 클랜이 심사를 통과한 뒤에 넘겨줄 수 있습니다");
		}
		int[] n = repo.moveRecruits(from.id(), to.id(), to.leaderUserId());
		repo.inheritLogo(from.id(), to.id());
		repo.deleteClan(from.id());
		String memo = body.memo() == null || body.memo().isBlank() ? null : body.memo().strip();
		audit.write(admin, new Entry("넘겨주기", Category.CONTENT, Tone.approve, "CLAN", to.id().toString(),
				"클랜 · [" + from.tag() + "] " + from.name() + " → [" + to.tag() + "] " + to.name(),
				join("모집 글 " + n[0] + "건", n[1] > 0 ? "마감으로 옮김 " + n[1] + "건" : null, memo), "managed"), ip);
		return new ClanHandedOver(to.id().toString(), n[0], n[1]);
	}

	// ─────────── 안쪽 ───────────

	private static ManagedRecruitBody form(ManagedRecruitBody body) {
		if (body == null || body.recruit() == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "모집 글 내용(recruit)을 보내 주세요");
		}
		return body;
	}

	private static ManagedRecruitRow row(RecruitRow r) {
		return new ManagedRecruitRow(r.id().toString(), r.title(), r.hidden() ? "HIDDEN" : r.status(), r.closesOn(),
				r.sourceUrl(), r.permissionNote(), r.createdAt());
	}

	/** 처리 기록 — "클랜 · [NOVA] Nova (미가입)" */
	private static Entry clanEntry(String action, String clanId, String tag, String name, String note) {
		return new Entry(action, Category.CONTENT, Tone.approve, "CLAN", clanId,
				"클랜 · [" + tag + "] " + name + " (미가입)", note, "managed");
	}

	/** 처리 기록 — "모집 글 · 제목", 메모 = 허락 메모 */
	private static Entry recruitEntry(String action, String recruitId, String title, String note) {
		return new Entry(action, Category.CONTENT, Tone.approve, "RECRUIT", recruitId,
				"모집 글 · " + (title == null ? "" : title.strip()), note == null ? null : note.strip(), "managed");
	}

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
