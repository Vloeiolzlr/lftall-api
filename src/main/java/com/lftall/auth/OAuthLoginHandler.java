package com.lftall.auth;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.lftall.common.error.ApiException;
import com.lftall.discord.DiscordLinkService;
import com.lftall.player.PlayerService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 구글 · 디스코드 로그인이 끝나면:
 * 1) user_identities 에 (구글 sub · 디스코드 id) 있으면 그 회원
 * 2) 없으면 같은 이메일 회원에 연결 — 제공자가 이메일을 "확인됨"으로 줄 때만 (남의 계정 가로채기 방지)
 * 3) 그것도 없으면 새로 가입 — 기본 PLAYER, 시작 주소에 ?role=HOST 가 있었으면 주최자 (#142) (비밀번호 없음, 약관 동의 시각 = 가입 시각)
 * → 세션 쿠키를 굽고 프론트로 돌려보냄: next 가 있으면 그쪽, 없으면 역할별 첫 화면
 * 실패하면 프론트 /login?error=코드
 * 디스코드 로그인은 LFTALL 공식 서버에도 넣음 (guilds.join, 봇 DM 이 닿게 — #35). 받은 디스코드 토큰은 쓰고 바로 버림
 */
public class OAuthLoginHandler implements AuthenticationSuccessHandler, AuthenticationFailureHandler {

	private static final Logger log = LoggerFactory.getLogger(OAuthLoginHandler.class);

	/** 제공자에서 받은 것을 한 모양으로 */
	record Profile(String provider, String providerUserId, String email, boolean emailVerified, String name,
			String handle) {
	}

	private final UserRepository users;
	private final SessionService sessions;
	private final AuthCookies cookies;
	private final OAuthCookieRepository oauthCookies;
	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;
	private final PlayerService players;
	private final String webOrigin;
	private final OAuth2AuthorizedClientService clients;
	private final DiscordLinkService discord;

	public OAuthLoginHandler(UserRepository users, SessionService sessions, AuthCookies cookies,
			OAuthCookieRepository oauthCookies, JdbcTemplate jdbc, TransactionTemplate tx, PlayerService players, String webOrigin,
			OAuth2AuthorizedClientService clients, DiscordLinkService discord) {
		this.clients = clients;
		this.discord = discord;
		this.users = users;
		this.sessions = sessions;
		this.cookies = cookies;
		this.oauthCookies = oauthCookies;
		this.jdbc = jdbc;
		this.tx = tx;
		this.players = players;
		this.webOrigin = webOrigin;
	}

	@Override
	public void onAuthenticationSuccess(HttpServletRequest req, HttpServletResponse res, Authentication authentication)
			throws IOException {
		SecurityContextHolder.clearContext(); // 우리 세션 표만 씀
		String next = oauthCookies.takeNext(req, res);
		User.Role signupRole = oauthCookies.takeRole(req, res);
		try {
			Profile p = profile((OAuth2AuthenticationToken) authentication);
			User user = tx.execute(s -> findOrCreate(p, signupRole));
			if (user.getRole() == User.Role.ADMIN) { // 관리자는 2단계 인증이 있는 관리자 로그인으로만 (#37)
				throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "OAUTH_FAILED", "로그인할 수 없는 계정입니다");
			}
			AuthService.checkCanLogin(user);
			String token = sessions.create(user.getId(), req.getHeader(HttpHeaders.USER_AGENT), req.getRemoteAddr());
			cookies.set(res, token, user.getRole());
			joinHome((OAuth2AuthenticationToken) authentication, p);
			String landing = switch (user.getRole()) { // session.ts landingPathFor
				case ORG -> "/me/org";
				case HOST -> "/"; // 대회 게시판이 생기면 /tournaments (#142)
				default -> "/postings";
			};
			res.sendRedirect(webOrigin + (next != null ? next : landing));
		}
		catch (ApiException e) {
			redirectError(res, e.code());
		}
	}

	@Override
	public void onAuthenticationFailure(HttpServletRequest req, HttpServletResponse res,
			AuthenticationException exception) throws IOException {
		oauthCookies.takeNext(req, res);
		oauthCookies.takeRole(req, res);
		log.info("OAuth 로그인 실패: {}", exception.getMessage());
		redirectError(res, "OAUTH_FAILED"); // 사용자가 취소 · state 만료 등
	}

	/** signupRole: 처음 가입할 때만 씀 (PLAYER · HOST, 없으면 PLAYER — #142) */
	User findOrCreate(Profile p, User.Role signupRole) {
		// 1) 이미 연결된 계정
		List<UUID> linked = jdbc.queryForList(
				"SELECT user_id FROM user_identities WHERE provider = ? AND provider_user_id = ?", UUID.class,
				p.provider(), p.providerUserId());
		if (!linked.isEmpty()) {
			jdbc.update("UPDATE user_identities SET handle = ?, display_name = ? WHERE provider = ? AND provider_user_id = ?",
					p.handle(), p.name(), p.provider(), p.providerUserId());
			return users.findById(linked.getFirst()).orElseThrow();
		}
		if (p.email() == null || p.email().isBlank()) {
			throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "OAUTH_EMAIL_REQUIRED",
					"이메일을 받을 수 없는 계정입니다");
		}
		User user = users.findByEmail(p.email()).orElse(null);
		if (user != null && user.getRole() == User.Role.ADMIN) {
			return user; // 관리자 계정에는 구글 · 디스코드를 연결하지 않음 (위에서 로그인도 막음)
		}
		if (user != null) {
			// 2) 같은 이메일 회원 — 확인된 이메일일 때만 연결
			if (!p.emailVerified()) {
				throw new ApiException(org.springframework.http.HttpStatus.CONFLICT, "OAUTH_EMAIL_UNVERIFIED",
						"이미 가입된 이메일입니다. 이메일로 로그인해 주세요");
			}
			List<String> already = jdbc.queryForList(
					"SELECT provider_user_id FROM user_identities WHERE user_id = ? AND provider = ?", String.class,
					user.getId(), p.provider());
			if (!already.isEmpty()) { // 이 회원에 다른 구글 · 디스코드 계정이 이미 연결됨
				throw new ApiException(org.springframework.http.HttpStatus.CONFLICT, "OAUTH_ALREADY_LINKED",
						"이 회원에는 다른 계정이 이미 연결돼 있습니다");
			}
			// 이메일 인증 안 된 비밀번호 계정 (#104) — 남이 이 이메일로 먼저 가입해 둔 것일 수 있음.
			// 구글 · 디스코드가 이메일 주인을 확인했으니 주인에게 주고, 먼저 만든 비밀번호 · 로그인은 모두 끊음
			// (주인이 비밀번호를 쓰려면 비밀번호 찾기로 새로 만듦)
			int taken = jdbc.update("""
					UPDATE users SET password_hash = NULL, email_verified_at = now()
					 WHERE id = ? AND email_verified_at IS NULL""", user.getId());
			if (taken > 0) {
				sessions.revokeAll(user.getId());
			}
		}
		else {
			// 3) 새로 가입 — 기본 PLAYER (2026-10-11 결정), ?role=HOST 면 주최자 (#142)
			User.Role role = signupRole == User.Role.HOST ? User.Role.HOST : User.Role.PLAYER;
			int max = role == User.Role.HOST ? 50 : 30; // 주최자 이름 50자 · 선수 닉네임 30자
			String name = (p.name() == null || p.name().isBlank()) ? p.email().substring(0, p.email().indexOf('@'))
					: p.name();
			user = new User(p.email(), null, role, name.length() > max ? name.substring(0, max) : name);
			// 로그인 버튼 아래 "계속하면 약관 · 개인정보처리방침에 동의하며 만 14세 이상" 문구 → 첫 가입 시각을 동의 시각으로 (7-11)
			user.agreeToTerms(Instant.now());
			user = users.saveAndFlush(user);
			if (p.emailVerified()) { // 구글 · 디스코드가 확인한 이메일 = 인증됨 (#104)
				jdbc.update("UPDATE users SET email_verified_at = now() WHERE id = ?", user.getId());
			}
			if (role == User.Role.PLAYER) { // 선수 프로필 줄 — 닉네임이 겹치면 뒤에 숫자 4자리 (2026-10-11 결정)
				players.createForSignup(user.getId(), user.getDisplayName(), null, true);
			}
		}
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle, display_name)
				VALUES (?, ?, ?, ?, ?)
				""", user.getId(), p.provider(), p.providerUserId(), p.handle(), p.name());
		return user;
	}

	/** 디스코드면 공식 서버에 넣기 (실패해도 로그인은 그대로). 토큰은 메모리에 남기지 않음 */
	private void joinHome(OAuth2AuthenticationToken auth, Profile p) {
		String registration = auth.getAuthorizedClientRegistrationId();
		OAuth2AuthorizedClient client = clients.loadAuthorizedClient(registration, auth.getName());
		if (client == null) {
			return;
		}
		clients.removeAuthorizedClient(registration, auth.getName());
		if ("DISCORD".equals(p.provider())) {
			discord.joinHome(p.providerUserId(), client.getAccessToken().getTokenValue());
		}
	}

	static Profile profile(OAuth2AuthenticationToken token) {
		Map<String, Object> a = token.getPrincipal().getAttributes();
		return switch (token.getAuthorizedClientRegistrationId()) {
			case "google" -> new Profile("GOOGLE", str(a.get("sub")), str(a.get("email")),
					Boolean.TRUE.equals(a.get("email_verified")), str(a.get("name")), null);
			case "discord" -> {
				// 새 디스코드 아이디는 discriminator 가 "0" → @이름, 옛 아이디는 이름#1234
				String username = str(a.get("username"));
				String disc = str(a.get("discriminator"));
				String handle = (disc == null || "0".equals(disc)) ? "@" + username : username + "#" + disc;
				String name = a.get("global_name") != null ? str(a.get("global_name")) : username;
				yield new Profile("DISCORD", str(a.get("id")), str(a.get("email")),
						Boolean.TRUE.equals(a.get("verified")), name, handle);
			}
			default -> throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "OAUTH_FAILED",
					"지원하지 않는 로그인 방식입니다");
		};
	}

	private void redirectError(HttpServletResponse res, String code) throws IOException {
		res.sendRedirect(UriComponentsBuilder.fromUriString(webOrigin).path("/login")
				.queryParam("error", code).build().toUriString());
	}

	private static String str(Object o) {
		return o == null ? null : o.toString();
	}

}
