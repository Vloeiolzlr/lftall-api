package com.lftall.clan;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanDtos.ClanForm;
import com.lftall.clan.ClanDtos.ClanProfile;
import com.lftall.clan.ClanDtos.ClanSettings;
import com.lftall.clan.ClanDtos.Created;
import com.lftall.clan.ClanDtos.DiscordServerCheck;
import com.lftall.clan.ClanDtos.DiscordStatus;
import com.lftall.clan.ClanDtos.DivisionForm;
import com.lftall.clan.ClanDtos.JoinForm;
import com.lftall.clan.ClanDtos.ListClan;
import com.lftall.clan.ClanDtos.ManageView;
import com.lftall.clan.ClanDtos.RoleForm;
import com.lftall.clan.ClanDtos.TransferForm;

/**
 * GET  /api/clans/discord/verify?serverId= → DiscordServerCheck (선수만. serverId 는 봇 초대 콜백이 붙기 전까지 임시)
 * POST /api/clans                          → { clanId } (선수만, 심사 대기 PENDING)
 * GET  /api/clans?game=&server=&league=&recruiting=&q=&sort= → ListClan[] (인증 클랜만)
 * GET  /api/clans/{id}                     → ClanProfile (심사 중 · 반려는 클랜장만)
 * POST   /api/clans/{id}/join-requests      → 204 (선수만, 디스코드 연결 필요)
 * DELETE /api/clans/{id}/join-requests/me   → 204 (내 대기 신청 취소)
 * POST   /api/clans/{id}/join-requests/{requestId}/approve | decline → 204 (클랜장 · 운영진)
 * GET    /api/clans/me/manage               → ManageView (클랜장 · 운영진, 아니면 404 → 프론트가 null)
 * PATCH  /api/clans/{id}                    → 204 (모집 · 초대 링크는 운영진도, 이름 · 태그 · 소개 · 정기 활동은 클랜장만)
 * GET    /api/clans/{id}/discord            → DiscordStatus (클랜장 · 운영진, 봇이 서버에 있는지)
 * PATCH  /api/clans/{id}/members/{playerId} → 204 { role } (클랜장만)
 * DELETE /api/clans/{id}/members/{playerId} → 204 (클랜장 · 운영진)
 * DELETE /api/clans/{id}/members/me        → 204 (클랜원 · 운영진 본인 탈퇴, 클랜장은 409 LEADER_CANNOT_LEAVE)
 * POST   /api/clans/{id}/transfer           → 204 { playerId } (클랜장만, 나는 운영진)
 * DELETE /api/clans/{id}                    → 204 (클랜장만, 되돌릴 수 없음)
 * POST   /api/clans/{id}/divisions          → 204 { game, server } (클랜장만, 관리자 심사 뒤 운영)
 */
@RestController
@RequestMapping("/api/clans")
public class ClanController {

	private final ClanService clans;
	private final ClanJoinService joins;
	private final ClanManageService manage;
	private final ClanDivisionService divisions;

	public ClanController(ClanService clans, ClanJoinService joins, ClanManageService manage,
			ClanDivisionService divisions) {
		this.clans = clans;
		this.joins = joins;
		this.manage = manage;
		this.divisions = divisions;
	}

	// GET 은 SecurityConfig 에서 열려 있음 → 비로그인이면 me 는 null (verify 는 서비스에서 401)
	@GetMapping("/discord/verify")
	public DiscordServerCheck verifyDiscord(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String serverId) {
		return clans.verifyDiscord(me, serverId);
	}

	@GetMapping
	public List<ListClan> list(@RequestParam(required = false) String game,
			@RequestParam(required = false) String server, @RequestParam(required = false) String league,
			@RequestParam(required = false) String recruiting, @RequestParam(required = false) String q,
			@RequestParam(required = false) String sort) {
		return clans.list(game, server, league, recruiting, q, sort);
	}

	@GetMapping("/{id}")
	public ClanProfile get(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return clans.get(id, me);
	}

	// POST 는 로그인 필요 → me 는 항상 있음
	@PostMapping
	public Created create(@AuthenticationPrincipal AuthSession me, @RequestBody ClanForm form) {
		return new Created(clans.create(me, form));
	}

	@PostMapping("/{id}/join-requests")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void join(@PathVariable String id, @AuthenticationPrincipal AuthSession me, @RequestBody JoinForm form) {
		joins.send(id, me, form);
	}

	@DeleteMapping("/{id}/join-requests/me")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancelJoin(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		joins.cancel(id, me);
	}

	@PostMapping("/{id}/join-requests/{requestId}/approve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void approve(@PathVariable String id, @PathVariable String requestId,
			@AuthenticationPrincipal AuthSession me) {
		joins.decide(id, requestId, me, true);
	}

	@PostMapping("/{id}/join-requests/{requestId}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void decline(@PathVariable String id, @PathVariable String requestId,
			@AuthenticationPrincipal AuthSession me) {
		joins.decide(id, requestId, me, false);
	}

	// ─────────── 클랜 관리 (#21) ───────────

	// GET 은 열려 있음 → 비로그인이면 서비스에서 401
	@GetMapping("/me/manage")
	public ManageView manage(@AuthenticationPrincipal AuthSession me) {
		return manage.mine(me);
	}

	@PatchMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void update(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody ClanSettings settings) {
		manage.update(id, me, settings);
	}

	// GET 은 열려 있음 → 비로그인이면 서비스에서 401
	@GetMapping("/{id}/discord")
	public DiscordStatus discordStatus(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return manage.discordStatus(id, me);
	}

	@PatchMapping("/{id}/members/{playerId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void setRole(@PathVariable String id, @PathVariable String playerId,
			@AuthenticationPrincipal AuthSession me, @RequestBody RoleForm form) {
		manage.setRole(id, playerId, me, form);
	}

	@DeleteMapping("/{id}/members/{playerId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void kick(@PathVariable String id, @PathVariable String playerId, @AuthenticationPrincipal AuthSession me) {
		manage.kick(id, playerId, me);
	}

	// "me" 는 {playerId} 보다 먼저 맞춰짐 (글자 그대로인 경로가 우선)
	@DeleteMapping("/{id}/members/me")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void leave(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		manage.leave(id, me);
	}

	@PostMapping("/{id}/transfer")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void transfer(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody TransferForm form) {
		manage.transfer(id, me, form);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void disband(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		manage.disband(id, me);
	}

	// ─────────── 게임 팀 추가 신청 (#55) ───────────

	@PostMapping("/{id}/divisions")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void addDivision(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody DivisionForm form) {
		divisions.add(id, me, form);
	}

}
