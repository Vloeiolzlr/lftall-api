package com.lftall.discord;

import java.io.IOException;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.discord.DiscordLinkService.Handle;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 디스코드 연결 · 봇 초대 (#35). 브라우저가 직접 여는 주소(GET)는 302 로 디스코드 · 프론트로 보냄
 * GET    /api/me/discord/connect?redirect=/me/settings → 디스코드 승인 화면 (api.ts discordConnectUrl)
 * GET    /api/me/discord/callback                     → {WEB_URL}/me/settings?discord=connected | error&code=…
 * POST   /api/me/discord                              → { handle } | 400 DISCORD_NOT_LINKED
 * DELETE /api/me/discord                              → 204 | 409 DISCORD_LOGIN_ACCOUNT
 * GET    /api/clans/discord/invite?redirect=           → 디스코드 봇 초대 화면 (가짜 디스코드면 &serverId= 로 서버 고름)
 *        &clanId=                                      → 봇 다시 초대 (클랜 서버 미리 고름, 클랜장 · 운영진, 7-13)
 * GET    /api/clans/discord/callback                   → {WEB_URL}{redirect}?discord=invited | error&code=…
 *                                                         (기본 /me/clan/new, 다시 초대면 /me/clan)
 */
@RestController
public class DiscordController {

	private final DiscordLinkService links;

	public DiscordController(DiscordLinkService links) {
		this.links = links;
	}

	@GetMapping("/api/me/discord/connect")
	public void connect(@AuthenticationPrincipal AuthSession me, @RequestParam(required = false) String redirect,
			HttpServletResponse res) throws IOException {
		res.sendRedirect(links.connectStart(me, redirect, res));
	}

	@GetMapping("/api/me/discord/callback")
	public void connectCallback(@AuthenticationPrincipal AuthSession me, @RequestParam(required = false) String code,
			@RequestParam(required = false) String state, @RequestParam(required = false) String error,
			HttpServletRequest req, HttpServletResponse res) throws IOException {
		res.sendRedirect(links.connectCallback(me, code, state, error, req, res));
	}

	@PostMapping("/api/me/discord")
	public Handle current(@AuthenticationPrincipal AuthSession me) {
		return links.current(me);
	}

	@DeleteMapping("/api/me/discord")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void disconnect(@AuthenticationPrincipal AuthSession me) {
		links.disconnect(me);
	}

	@GetMapping("/api/clans/discord/invite")
	public void invite(@AuthenticationPrincipal AuthSession me, @RequestParam(required = false) String redirect,
			@RequestParam(required = false) String serverId, @RequestParam(required = false) String clanId,
			HttpServletResponse res) throws IOException {
		res.sendRedirect(links.inviteStart(me, redirect, serverId, clanId, res));
	}

	@GetMapping("/api/clans/discord/callback")
	public void inviteCallback(@AuthenticationPrincipal AuthSession me, @RequestParam(required = false) String code,
			@RequestParam(required = false) String state, @RequestParam(name = "guild_id", required = false) String guildId,
			@RequestParam(required = false) String error, HttpServletRequest req, HttpServletResponse res)
			throws IOException {
		res.sendRedirect(links.inviteCallback(me, code, state, guildId, error, req, res));
	}

}
