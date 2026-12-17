package com.lftall.admin;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.ManagedDtos.ClanHandedOver;
import com.lftall.admin.ManagedDtos.ClanHandoverBody;
import com.lftall.admin.ManagedDtos.HandedOver;
import com.lftall.admin.ManagedDtos.HandoverBody;
import com.lftall.admin.ManagedDtos.ManagedClan;
import com.lftall.admin.ManagedDtos.ManagedOrg;
import com.lftall.admin.ManagedDtos.ManagedPostingBody;
import com.lftall.admin.ManagedDtos.ManagedRecruitBody;
import com.lftall.admin.ManagedDtos.PlayerHandedOver;
import com.lftall.admin.ManagedDtos.PlayerHandoverBody;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanDtos;
import com.lftall.clan.ClanDtos.ClanProfile;
import com.lftall.clan.ClanDtos.ManagedClanForm;
import com.lftall.clan.RecruitDtos.ManagedRecruit;
import com.lftall.clan.RecruitDtos.RecruitSaved;
import com.lftall.common.error.ApiException;
import com.lftall.org.OrgDtos;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.player.PlayerDtos.ManagedPlayer;
import com.lftall.player.PlayerDtos.PlayerPatch;
import com.lftall.posting.PostingDtos.ManagedPosting;
import com.lftall.posting.PostingDtos.Saved;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 미가입 팀 공고 대신 올리기 (#110) — 모든 관리자. 비관리자는 404 (SecurityConfig · AdminService.current).
 * 숨김 · 해제 · 마감 · 삭제는 기존 공고 관리 주소 (/api/admin/postings/{id}/...) 를 그대로 씀.
 * 미가입 클랜 모집 글 대신 올리기 (#112) — /managed-clans · /managed-recruits. 모집 글 마감 · 삭제는 여기서, 숨김은 신고 처리
 * 선수 대신 등록 (#126) — /managed-players. 숨김은 신고 처리, 삭제는 완전 삭제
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

	// ─────────── 클랜 (#112) ───────────

	@GetMapping("/managed-clans")
	public List<ManagedClan> clans(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return managed.clans();
	}

	/** 201 { clanId } */
	@PostMapping("/managed-clans")
	@ResponseStatus(HttpStatus.CREATED)
	public ClanDtos.Created createClan(@AuthenticationPrincipal AuthSession me, @RequestBody ManagedClanForm body,
			HttpServletRequest req) {
		return new ClanDtos.Created(managed.createClan(admins.current(me), body, req.getRemoteAddr()));
	}

	@PatchMapping("/managed-clans/{id}")
	public ClanProfile updateClan(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@RequestBody ManagedClanForm body, HttpServletRequest req) {
		return managed.updateClan(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/managed-clans/{id}/handover")
	public ClanHandedOver handoverClan(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody ClanHandoverBody body, HttpServletRequest req) {
		return managed.handoverClan(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	/** 201 { recruitId } */
	@PostMapping("/managed-clans/{id}/recruits")
	@ResponseStatus(HttpStatus.CREATED)
	public RecruitSaved createRecruit(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@RequestBody ManagedRecruitBody body, HttpServletRequest req) {
		return new RecruitSaved(managed.createRecruit(admins.current(me), uuid(id), body, req.getRemoteAddr()));
	}

	@GetMapping("/managed-recruits/{id}")
	public ManagedRecruit recruit(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return managed.recruit(uuid(id));
	}

	@PatchMapping("/managed-recruits/{id}")
	public RecruitSaved updateRecruit(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@RequestBody ManagedRecruitBody body, HttpServletRequest req) {
		return new RecruitSaved(managed.updateRecruit(admins.current(me), uuid(id), body, req.getRemoteAddr()));
	}

	@PostMapping("/managed-recruits/{id}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void closeRecruit(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		managed.closeRecruit(admins.current(me), uuid(id), req.getRemoteAddr());
	}

	@DeleteMapping("/managed-recruits/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteRecruit(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		managed.deleteRecruit(admins.current(me), uuid(id), req.getRemoteAddr());
	}

	// ─────────── 선수 (#126) ───────────

	@GetMapping("/managed-players")
	public List<ManagedPlayer> players(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return managed.players();
	}

	/** 201 ManagedPlayer. body = PlayerProfile 과 같은 키 + contact · permissionNote · ageConfirmed */
	@PostMapping("/managed-players")
	@ResponseStatus(HttpStatus.CREATED)
	public ManagedPlayer createPlayer(@AuthenticationPrincipal AuthSession me, @Valid @RequestBody PlayerPatch body,
			HttpServletRequest req) {
		return managed.createPlayer(admins.current(me), body, req.getRemoteAddr());
	}

	@GetMapping("/managed-players/{id}")
	public ManagedPlayer player(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return managed.player(uuid(id));
	}

	/** 보낸 키만 바꿈 (null 을 보내면 지움, 허락 메모는 못 지움) */
	@PatchMapping("/managed-players/{id}")
	public ManagedPlayer updatePlayer(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody PlayerPatch body, HttpServletRequest req) {
		return managed.updatePlayer(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@DeleteMapping("/managed-players/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deletePlayer(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		managed.deletePlayer(admins.current(me), uuid(id), req.getRemoteAddr());
	}

	@PostMapping("/managed-players/{id}/handover")
	public PlayerHandedOver handoverPlayer(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody PlayerHandoverBody body, HttpServletRequest req) {
		return managed.handoverPlayer(admins.current(me), uuid(id), body, req.getRemoteAddr());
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
