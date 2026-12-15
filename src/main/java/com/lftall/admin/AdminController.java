package com.lftall.admin;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.lftall.admin.AdminDtos.AdminMe;
import com.lftall.admin.AdminDtos.ClanApplication;
import com.lftall.admin.AdminDtos.MemoBody;
import com.lftall.admin.AdminDtos.RejectBody;
import com.lftall.admin.AdminDtos.VerifyRequest;
import com.lftall.admin.DisputeDtos.ClanWarDispute;
import com.lftall.admin.DisputeDtos.DecideBody;
import com.lftall.admin.MemberDtos.Member;
import com.lftall.admin.MemberDtos.MemberProfile;
import com.lftall.admin.MemberDtos.OrgHideBody;
import com.lftall.admin.MemberDtos.ProfileEditBody;
import com.lftall.admin.MemberDtos.RoleBody;
import com.lftall.admin.MemberDtos.SuspendBody;
import com.lftall.admin.MemberDtos.WarnBody;
import com.lftall.admin.PostingAdminDtos.AdminPosting;
import com.lftall.admin.PostingAdminDtos.CloseBody;
import com.lftall.admin.PostingAdminDtos.DeleteBody;
import com.lftall.admin.PostingAdminDtos.HideBody;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.report.ReportDtos.DismissBody;
import com.lftall.report.ReportDtos.ReportCase;
import com.lftall.report.ReportDtos.ResolveBody;
import com.lftall.site.BannerService;
import com.lftall.site.NoticeService;
import com.lftall.site.SiteDtos.AdminBanner;
import com.lftall.site.SiteDtos.AdminNotice;
import com.lftall.site.SiteDtos.NoticeId;
import com.lftall.site.SiteDtos.NoticeInput;
import com.lftall.site.SiteDtos.Reach;
import com.lftall.site.SiteDtos.SlotBody;
import com.lftall.upload.UploadController.UploadResult;
import com.lftall.upload.UploadService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/** API.md "관리자" — 내 정보 · 구단 인증 심사 · 클랜 심사 · 신고 · 대전 분쟁 판정 · 회원 관리 · 공고 관리 · 배너 · 서비스 공지. 관리자가 아니면 전부 404 (SecurityConfig + AdminService) */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

	private final AdminService admins;
	private final VerifyService verifications;
	private final ClanReviewService clans;
	private final ReportReviewService reports;
	private final DisputeReviewService disputes;
	private final MemberService members;
	private final MemberProfileService memberProfiles;
	private final MemberRoleService memberRoles;
	private final OrgHideService orgHides;
	private final PostingAdminService postings;
	private final BannerService banners;
	private final NoticeService notices;
	private final UploadService uploads;

	public AdminController(AdminService admins, VerifyService verifications, ClanReviewService clans,
			ReportReviewService reports, DisputeReviewService disputes, MemberService members,
			MemberProfileService memberProfiles, MemberRoleService memberRoles, PostingAdminService postings,
			BannerService banners, NoticeService notices, UploadService uploads, OrgHideService orgHides) {
		this.admins = admins;
		this.verifications = verifications;
		this.clans = clans;
		this.reports = reports;
		this.disputes = disputes;
		this.members = members;
		this.memberProfiles = memberProfiles;
		this.memberRoles = memberRoles;
		this.postings = postings;
		this.banners = banners;
		this.notices = notices;
		this.uploads = uploads;
		this.orgHides = orgHides;
	}

	@GetMapping("/me")
	public AdminMe me(@AuthenticationPrincipal AuthSession me) {
		return admins.me(me);
	}

	@GetMapping("/verifications")
	public List<VerifyRequest> verifications(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		return verifications.list(admins.current(me), status);
	}

	@PostMapping("/verifications/{id}/approve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void approve(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		verifications.approve(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@PostMapping("/verifications/{id}/reject")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reject(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody RejectBody body, HttpServletRequest req) {
		verifications.reject(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	// ─────────── 클랜 심사 (6-2) — {id} = clanId ───────────

	@GetMapping("/clans")
	public List<ClanApplication> clans(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return clans.list(status);
	}

	@PostMapping("/clans/{id}/approve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void approveClan(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		clans.approve(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@PostMapping("/clans/{id}/reject")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void rejectClan(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody RejectBody body, HttpServletRequest req) {
		clans.reject(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	// ─────────── 신고 (6-3) — {id} = 묶음 id (ReportCase.reportId) ───────────

	@GetMapping("/reports")
	public List<ReportCase> reports(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return reports.list(status);
	}

	@PostMapping("/reports/{id}/resolve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void resolveReport(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ResolveBody body, HttpServletRequest req) {
		reports.resolve(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/reports/{id}/dismiss")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void dismissReport(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) DismissBody body, HttpServletRequest req) {
		reports.dismiss(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	// ─────────── 대전 분쟁 판정 (6-4) — {id} = 분쟁 id (ClanWarDispute.id) ───────────

	@GetMapping("/clan-war-disputes")
	public List<ClanWarDispute> disputes(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return disputes.list(status);
	}

	@PostMapping("/clan-war-disputes/{id}/decide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void decideDispute(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody DecideBody body, HttpServletRequest req) {
		disputes.decide(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	// ─────────── 회원 관리 (6-5) — {id} = 회원 id (Member.memberId) ───────────

	@GetMapping("/members")
	public List<Member> members(@AuthenticationPrincipal AuthSession me, @RequestParam(required = false) String q,
			@RequestParam(required = false) String role, @RequestParam(required = false) String status) {
		admins.current(me);
		return members.list(q, role, status);
	}

	@PostMapping("/members/{id}/warn")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void warnMember(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody WarnBody body, HttpServletRequest req) {
		members.warn(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/members/{id}/suspend")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void suspendMember(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody SuspendBody body, HttpServletRequest req) {
		members.suspend(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/members/{id}/unsuspend")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void unsuspendMember(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		members.unsuspend(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@PostMapping("/members/{id}/withdraw")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void withdrawMember(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		members.withdraw(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	// 잘못 가입한 회원 역할 바꾸기 (#144) — 활동 있으면 409 ROLE_HAS_ACTIVITY, 바꾸면 그 회원 세션 전부 끊김

	@PostMapping("/members/{id}/role")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void changeMemberRole(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody RoleBody body, HttpServletRequest req) {
		memberRoles.change(admins.current(me), uuid(id), body.role(), body.reason(), req.getRemoteAddr());
	}

	// 구단 숨기기 · 다시 보이기 (#193) — {id} = 구단 계정 회원 id, 구단이 숨으면 그 공고도 같이 안 보임

	@PostMapping("/members/{id}/org/hide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void hideMemberOrg(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody OrgHideBody body, HttpServletRequest req) {
		orgHides.hide(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/members/{id}/org/unhide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void unhideMemberOrg(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		orgHides.unhide(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	// 회원 프로필 보기 · 수정 (#100) — 선수 · 구단 둘 다, 사유 필수

	@GetMapping("/members/{id}/profile")
	public MemberProfile memberProfile(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return memberProfiles.get(uuid(id));
	}

	@PatchMapping("/members/{id}/profile")
	public MemberProfile editMemberProfile(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ProfileEditBody body, HttpServletRequest req) {
		return memberProfiles.edit(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	// ─────────── 공고 관리 (6-6) — {id} = 공고 id (AdminPosting.postingId) ───────────

	@GetMapping("/postings")
	public List<AdminPosting> postings(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String q, @RequestParam(required = false) String level,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return postings.list(q, level, status);
	}

	@PostMapping("/postings/{id}/hide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void hidePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody HideBody body, HttpServletRequest req) {
		postings.hide(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/postings/{id}/unhide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void unhidePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		postings.unhide(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@PostMapping("/postings/{id}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void closePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody CloseBody body, HttpServletRequest req) {
		postings.close(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@DeleteMapping("/postings/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deletePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody DeleteBody body, HttpServletRequest req) {
		postings.delete(admins.current(me), uuid(id), body.memo(), req.getRemoteAddr());
	}

	// ─────────── 배너 (6-7) — {slot} = hero · band · list ───────────

	@GetMapping("/banners")
	public Map<String, List<AdminBanner>> banners(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return banners.all();
	}

	@PutMapping("/banners/{slot}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void saveBannerSlot(@AuthenticationPrincipal AuthSession me, @PathVariable String slot,
			@Valid @RequestBody SlotBody body, HttpServletRequest req) {
		banners.save(admins.current(me), slot, body.items(), req.getRemoteAddr());
	}

	/** 배너 이미지 (multipart: file) → 201 { url } — 공개 버킷, PNG · JPG · WEBP 10MB */
	@PostMapping(path = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	public UploadResult uploadBanner(@AuthenticationPrincipal AuthSession me,
			@RequestParam(name = "file", required = false) MultipartFile file) {
		return new UploadResult(uploads.uploadBanner(admins.current(me).userId(), file));
	}

	// ─────────── 서비스 공지 (6-7) — {id} = 공지 id (AdminNotice.noticeId) ───────────

	@GetMapping("/notices")
	public List<AdminNotice> notices(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return notices.list();
	}

	@GetMapping("/notices/reach")
	public Reach noticeReach(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String audience) {
		admins.current(me);
		return notices.reach(audience);
	}

	@PostMapping("/notices")
	@ResponseStatus(HttpStatus.CREATED)
	public NoticeId createNotice(@AuthenticationPrincipal AuthSession me, @Valid @RequestBody NoticeInput body,
			HttpServletRequest req) {
		return notices.create(admins.current(me), body, req.getRemoteAddr());
	}

	@PutMapping("/notices/{id}")
	public NoticeId saveNoticeDraft(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody NoticeInput body, HttpServletRequest req) {
		return notices.saveDraft(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	/** {id} 가 "new-…" 면 새 공지를 만들며 게시 */
	@PostMapping("/notices/{id}/publish")
	public NoticeId publishNotice(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody NoticeInput body, HttpServletRequest req) {
		return notices.publish(admins.current(me), id, body, req.getRemoteAddr());
	}

	@PostMapping("/notices/{id}/end")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void endNotice(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		notices.end(admins.current(me), uuid(id), req.getRemoteAddr());
	}

	@DeleteMapping("/notices/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteNotice(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		notices.delete(admins.current(me), uuid(id), req.getRemoteAddr());
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

}
