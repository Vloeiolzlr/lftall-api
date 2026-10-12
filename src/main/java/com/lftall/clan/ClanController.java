package com.lftall.clan;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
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
import com.lftall.clan.ClanDtos.Created;
import com.lftall.clan.ClanDtos.DiscordServerCheck;
import com.lftall.clan.ClanDtos.JoinForm;
import com.lftall.clan.ClanDtos.ListClan;

/**
 * GET  /api/clans/discord/verify?serverId= → DiscordServerCheck (선수만. serverId 는 봇 초대 콜백이 붙기 전까지 임시)
 * POST /api/clans                          → { clanId } (선수만, 심사 대기 PENDING)
 * GET  /api/clans?game=&server=&league=&recruiting=&q=&sort= → ListClan[] (인증 클랜만)
 * GET  /api/clans/{id}                     → ClanProfile (심사 중 · 반려는 클랜장만)
 * POST   /api/clans/{id}/join-requests      → 204 (선수만, 디스코드 연결 필요)
 * DELETE /api/clans/{id}/join-requests/me   → 204 (내 대기 신청 취소)
 * POST   /api/clans/{id}/join-requests/{requestId}/approve | decline → 204 (클랜장 · 운영진)
 */
@RestController
@RequestMapping("/api/clans")
public class ClanController {

	private final ClanService clans;
	private final ClanJoinService joins;

	public ClanController(ClanService clans, ClanJoinService joins) {
		this.clans = clans;
		this.joins = joins;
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

}
