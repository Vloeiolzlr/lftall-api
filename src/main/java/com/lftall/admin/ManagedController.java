package com.lftall.admin;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.ManagedDtos.HandedOver;
import com.lftall.admin.ManagedDtos.HandoverBody;
import com.lftall.admin.ManagedDtos.ManagedOrg;
import com.lftall.admin.ManagedDtos.ManagedPostingBody;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.org.OrgDtos;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.posting.PostingDtos.ManagedPosting;
import com.lftall.posting.PostingDtos.Saved;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 미가입 팀 공고 대신 올리기 (#110) — 모든 관리자. 비관리자는 404 (SecurityConfig · AdminService.current).
 * 숨김 · 해제 · 마감 · 삭제는 기존 공고 관리 주소 (/api/admin/postings/{id}/...) 를 그대로 씀
 */
@RestController
@RequestMapping("/api/admin")
public class ManagedController {

	private final AdminService admins;
	private final ManagedService managed;

	public ManagedController(AdminService admins, ManagedService managed) {
		this.admins = admins;
		this.managed = managed;
	}

	@GetMapping("/managed-orgs")
	public List<ManagedOrg> list(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return managed.list();
	}

	/** 201 { orgId } */
	@PostMapping("/managed-orgs")
	@ResponseStatus(HttpStatus.CREATED)
	public OrgDtos.Saved createOrg(@AuthenticationPrincipal AuthSession me, @RequestBody OrgForm body,
			HttpServletRequest req) {
		return managed.createOrg(admins.current(me), body, req.getRemoteAddr());
	}

	@PatchMapping("/managed-orgs/{id}")
	public OrgProfile updateOrg(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@RequestBody OrgForm body, HttpServletRequest req) {
		return managed.updateOrg(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/managed-orgs/{id}/handover")
	public HandedOver handover(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody HandoverBody body, HttpServletRequest req) {
		return managed.handover(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	/** 201 { postingId } */
	@PostMapping("/managed-orgs/{id}/postings")
	@ResponseStatus(HttpStatus.CREATED)
	public Saved createPosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@RequestBody ManagedPostingBody body, HttpServletRequest req) {
		return managed.createPosting(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@GetMapping("/managed-postings/{id}")
	public ManagedPosting posting(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return managed.posting(uuid(id));
	}

	@PatchMapping("/managed-postings/{id}")
	public Saved updatePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@RequestBody ManagedPostingBody body, HttpServletRequest req) {
		return managed.updatePosting(admins.current(me), uuid(id), body, req.getRemoteAddr());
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
