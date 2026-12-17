package com.lftall.admin;

import static com.lftall.common.Ids.uuid;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminDtos.MemoBody;
import com.lftall.admin.MemberDtos.Member;
import com.lftall.admin.MemberDtos.MemberProfile;
import com.lftall.admin.MemberDtos.OrgHideBody;
import com.lftall.admin.MemberDtos.ProfileEditBody;
import com.lftall.admin.MemberDtos.RoleBody;
import com.lftall.admin.MemberDtos.SuspendBody;
import com.lftall.admin.MemberDtos.WarnBody;
import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/** API.md "관리자" — 회원 관리 (경고 · 정지 · 탈퇴 · 역할 · 구단 숨김 · 프로필). 관리자가 아니면 전부 404 (SecurityConfig + AdminService) */
@RestController
@RequestMapping("/api/admin")
public class AdminMemberController {

	private final AdminService admins;
	private final MemberService members;
	private final MemberRoleService memberRoles;
	private final OrgHideService orgHides;
	private final MemberProfileService memberProfiles;

	public AdminMemberController(AdminService admins, MemberService members, MemberRoleService memberRoles, OrgHideService orgHides,
			MemberProfileService memberProfiles) {
		this.admins = admins;
		this.members = members;
		this.memberRoles = memberRoles;
		this.orgHides = orgHides;
		this.memberProfiles = memberProfiles;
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

}
