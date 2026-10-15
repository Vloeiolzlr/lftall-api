package com.lftall.discord;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.lftall.auth.OAuthCookieRepository;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;
import com.lftall.discord.DiscordClient.DiscordException;
import com.lftall.discord.DiscordClient.DiscordUser;
import com.lftall.discord.DiscordClient.Token;
import com.lftall.notification.NotificationDtos.AlertPref;
import com.lftall.notification.NotificationService;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 디스코드 계정 연결 · 해제, 클랜 등록용 봇 초대 (2026-10-12 결정, #35)
 * - 연결: GET /api/me/discord/connect?redirect= → 디스코드 승인(identify guilds.join) → /api/me/discord/callback
 *   → 저장 + LFTALL 공식 서버에 넣음(봇 DM 이 닿게) → {WEB_URL}{redirect}?discord=connected
 *   다른 회원이 쓰는 디스코드면 ?discord=error&code=DISCORD_TAKEN
 * - 해제: 디스코드로 가입한 계정(비밀번호 · 구글 없음)은 409 DISCORD_LOGIN_ACCOUNT. 해제하면 DM 스위치 모두 끔,
 *   프로필의 디스코드(연결된 핸들)도 사라짐
 * - 봇 초대: GET /api/clans/discord/invite?redirect= → 디스코드 봇 초대(bot identify) → /api/clans/discord/callback
 *   → "이 회원이 이 서버에 봇을 초대함" 기록 → {WEB_URL}{redirect}?discord=invited (verify 가 30분 안의 기록을 씀)
 * - 봇 다시 초대 (7-13 결정): ?clanId= 를 붙이면 그 클랜 서버를 미리 골라 둠 (클랜장 · 운영진만, 아니면
 *   ?discord=error&code=NOT_CLAN_STAFF). 다른 서버에 초대하면 기록하지 않고 ?discord=error&code=DISCORD_WRONG_SERVER
 * - 중간 상태(state · 돌아갈 주소)는 10분짜리 쿠키 하나 — 콜백의 state 와 같아야 진행
 */
@Service
public class DiscordLinkService {

	private static final Logger log = LoggerFactory.getLogger(DiscordLinkService.class);

	static final String STATE_COOKIE = "lftall_discord_oauth";
	private static final Duration STATE_TTL = Duration.ofMinutes(10);
	private static final String LINK = "LINK";
	private static final String BOT = "BOT";
	private static final SecureRandom RANDOM = new SecureRandom();

	public record Handle(String handle) {
	}

	private final DiscordClient discord;
	private final DiscordLinkRepository links;
	private final TransactionTemplate tx;
	private final String webUrl;
	private final String apiUrl;
	private final String homeGuildId;
	private final boolean secure;

	public DiscordLinkService(DiscordClient discord, DiscordLinkRepository links, TransactionTemplate tx,
			@Value("${lftall.web-url:http://localhost:3000}") String webUrl,
			@Value("${lftall.api-url:http://localhost:8080}") String apiUrl,
			@Value("${lftall.discord.home-guild-id:}") String homeGuildId,
			@Value("${lftall.auth.cookie-secure:true}") boolean secure) {
		this.discord = discord;
		this.links = links;
		this.tx = tx;
		this.webUrl = webUrl;
		this.apiUrl = apiUrl;
		this.homeGuildId = homeGuildId == null || homeGuildId.isBlank() ? null : homeGuildId.trim();
		this.secure = secure;
	}

	// ─────────── 연결 ───────────

	/** GET /api/me/discord/connect — 디스코드 승인 화면 주소 (비로그인이면 로그인 화면) */
	public String connectStart(AuthSession viewer, String redirect, HttpServletResponse res) {
		String back = back(redirect, "/me/settings");
		if (viewer == null) {
			return login(back);
		}
		String state = start(res, LINK, back, null);
		return discord.authorizeUrl("identify guilds.join", callback("/api/me/discord/callback"), state, null);
	}

	/** GET /api/me/discord/callback — 돌아갈 프론트 주소 */
	public String connectCallback(AuthSession viewer, String code, String state, String error, HttpServletRequest req,
			HttpServletResponse res) {
		String[] saved = finish(req, res, LINK);
		String back = saved == null ? "/me/settings" : saved[1];
		if (viewer == null) {
			return login(back);
		}
		if (saved == null || !saved[0].equals(state)) {
			return web(back, "error", "DISCORD_STATE");
		}
		if (error != null || code == null) {
			return web(back, "error", "DISCORD_CANCELED");
		}
		DiscordUser user;
		Token token;
		try {
			token = discord.exchange(code, callback("/api/me/discord/callback"));
			user = discord.me(token.accessToken());
		}
		catch (DiscordException e) {
			log.warn("디스코드 연결 실패: {}", e.getMessage());
			return web(back, "error", "DISCORD_FAILED");
		}
		UUID me = viewer.userId();
		boolean taken = Boolean.TRUE.equals(tx.execute(s -> {
			UUID owner = links.owner(user.id()).orElse(null);
			if (owner != null && !owner.equals(me)) {
				return true;
			}
			links.link(me, user.id(), user.handle(), user.name());
			return false;
		}));
		if (taken) {
			return web(back, "error", "DISCORD_TAKEN");
		}
		joinHome(user.id(), token.accessToken());
		return web(back, "connected", null);
	}

	/** 로그인 · 연결 때 LFTALL 공식 서버에 넣기 — 실패해도 연결은 그대로 (DM 이 안 닿으면 이메일로 대체) */
	public void joinHome(String discordUserId, String accessToken) {
		if (homeGuildId == null) {
			return;
		}
		try {
			discord.addToGuild(homeGuildId, discordUserId, accessToken);
		}
		catch (DiscordException e) {
			log.warn("공식 서버에 넣기 실패: {}", e.getMessage());
		}
	}

	/** POST /api/me/discord — 연결돼 있으면 { handle } (팝업으로 연결한 뒤 화면이 다시 읽음) */
	public Handle current(AuthSession viewer) {
		return new Handle(links.handle(requireLogin(viewer)).orElseThrow(
				() -> new ApiException(HttpStatus.BAD_REQUEST, "DISCORD_NOT_LINKED", "디스코드를 먼저 연결해 주세요")));
	}

	/** DELETE /api/me/discord */
	public void disconnect(AuthSession viewer) {
		UUID me = requireLogin(viewer);
		tx.executeWithoutResult(s -> {
			if (links.loginInfo(me).orElseThrow(ApiException::unauthorized).discordOnly()) {
				throw new ApiException(HttpStatus.CONFLICT, "DISCORD_LOGIN_ACCOUNT",
						"디스코드로 로그인한 계정은 연결을 해제할 수 없습니다");
			}
			links.unlink(me);
			Map<String, AlertPref> defaults = NotificationService.defaults(viewer.role().name());
			var kinds = new ArrayList<String>(defaults.keySet());
			List<Boolean> email = kinds.stream().map(k -> defaults.get(k).email()).toList();
			links.dmOff(me, kinds, email);
		});
	}

	// ─────────── 봇 초대 (클랜 등록) ───────────

	/**
	 * GET /api/clans/discord/invite — 봇 초대 화면 주소. fakeServerId 는 가짜 디스코드일 때만 씀.
	 * clanId 가 있으면 다시 초대 — 그 클랜 서버를 미리 고르고 콜백에서 같은 서버인지 확인
	 */
	public String inviteStart(AuthSession viewer, String redirect, String fakeServerId, String clanId,
			HttpServletResponse res) {
		String back = back(redirect, clanId == null ? "/me/clan/new" : "/me/clan");
		if (viewer == null) {
			return login(back);
		}
		String expect = null;
		if (clanId != null) {
			expect = clanServer(clanId, viewer.userId());
			if (expect == null) {
				return web(back, "error", "NOT_CLAN_STAFF");
			}
		}
		String state = start(res, BOT, back, expect);
		return discord.authorizeUrl("bot identify", callback("/api/clans/discord/callback"), state,
				expect != null ? expect : fakeServerId);
	}

	/** GET /api/clans/discord/callback?code&state&guild_id */
	public String inviteCallback(AuthSession viewer, String code, String state, String guildId, String error,
			HttpServletRequest req, HttpServletResponse res) {
		String[] saved = finish(req, res, BOT);
		String back = saved == null ? "/me/clan/new" : saved[1];
		if (viewer == null) {
			return login(back);
		}
		if (saved == null || !saved[0].equals(state)) {
			return web(back, "error", "DISCORD_STATE");
		}
		if (error != null || code == null) {
			return web(back, "error", "DISCORD_CANCELED");
		}
		try {
			Token token = discord.exchange(code, callback("/api/clans/discord/callback"));
			String server = token.guildId() != null ? token.guildId() : guildId;
			if (server == null) {
				return web(back, "error", "DISCORD_FAILED");
			}
			if (saved[2] != null && !saved[2].equals(server)) { // 다시 초대인데 클랜 서버가 아님
				return web(back, "error", "DISCORD_WRONG_SERVER");
			}
			DiscordUser inviter = discord.me(token.accessToken());
			links.saveInvite(viewer.userId(), server, inviter.id());
			return web(back, "invited", null);
		}
		catch (DiscordException e) {
			log.warn("봇 초대 콜백 실패: {}", e.getMessage());
			return web(back, "error", "DISCORD_FAILED");
		}
	}

	// ─────────── 안쪽 ───────────

	/** 다시 초대할 클랜의 디스코드 서버 — 인증 클랜의 클랜장 · 운영진이 아니면 null */
	private String clanServer(String clanId, UUID userId) {
		try {
			return links.staffClanServer(UUID.fromString(clanId.strip()), userId).orElse(null);
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** state 를 만들어 쿠키에 (목적 · state · 돌아갈 주소 · 다시 초대면 클랜 서버) */
	private String start(HttpServletResponse res, String purpose, String back, String expectServer) {
		byte[] b = new byte[24];
		RANDOM.nextBytes(b);
		String state = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
		String value = Base64.getUrlEncoder().withoutPadding()
				.encodeToString((purpose + "\n" + state + "\n" + back + (expectServer == null ? "" : "\n" + expectServer))
					.getBytes(StandardCharsets.UTF_8));
		cookie(res, value, STATE_TTL);
		return state;
	}

	/** 쿠키를 지우면서 { state, 돌아갈 주소, 클랜 서버(없으면 null) } — 없거나 목적이 다르면 null */
	private String[] finish(HttpServletRequest req, HttpServletResponse res, String purpose) {
		String value = null;
		if (req.getCookies() != null) {
			for (Cookie c : req.getCookies()) {
				if (STATE_COOKIE.equals(c.getName())) {
					value = c.getValue();
				}
			}
		}
		cookie(res, "", Duration.ZERO);
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			String[] p = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("\n", 4);
			if (p.length < 3 || !purpose.equals(p[0])) {
				return null;
			}
			String back = OAuthCookieRepository.safeNext(p[2]);
			return new String[] { p[1], back == null ? "/" : back, p.length == 4 ? p[3] : null };
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	private void cookie(HttpServletResponse res, String value, Duration maxAge) {
		res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(STATE_COOKIE, value).httpOnly(true).secure(secure)
				.sameSite("Lax").path("/api").maxAge(maxAge).build().toString());
	}

	private String callback(String path) {
		return apiUrl + path;
	}

	private static String back(String redirect, String fallback) {
		String safe = OAuthCookieRepository.safeNext(redirect);
		return safe == null ? fallback : safe;
	}

	private String login(String back) {
		return UriComponentsBuilder.fromUriString(webUrl).path("/login").queryParam("next", back).encode().build()
				.toUriString();
	}

	/** {WEB_URL}{back}?discord=result[&code=…] */
	private String web(String back, String result, String code) {
		var b = UriComponentsBuilder.fromUriString(webUrl + back).queryParam("discord", result);
		if (code != null) {
			b.queryParam("code", code);
		}
		return b.encode().build().toUriString();
	}

	private static UUID requireLogin(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		return viewer.userId();
	}

}
