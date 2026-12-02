package com.lftall.auth;

import java.io.IOException;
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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 구글 · 디스코드 로그인이 끝나면:
 * 1) user_identities 에 (구글 sub · 디스코드 id) 있으면 그 회원
 * 2) 없으면 같은 이메일 회원에 연결 — 제공자가 이메일을 "확인됨"으로 줄 때만 (남의 계정 가로채기 방지)
 * → 세션 쿠키를 굽고 프론트로 돌려보냄: next 가 있으면 그쪽, 없으면 역할별 첫 화면
 * 3) 그것도 없으면 계정을 바로 만들지 않음 (#154): 가입 대기(oauth_signups)에 30분 두고 쿠키 lftall_oauth_signup 을 구운 뒤
 *    프론트 /signup/social 로 보냄 → 회원 종류 · 이름 · 약관을 고르면 POST /api/auth/oauth/signup 이 가입시킴.
 *    시작 주소의 ?role= 은 그 화면의 처음 선택값으로만 씀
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
	private final String webOrigin;
	private final OAuth2AuthorizedClientService clients;
	private final DiscordLinkService discord;
	private final OAuthSignupService signups;

	public OAuthLoginHandler(UserRepository users, SessionService sessions, AuthCookies cookies,
			OAuthCookieRepository oauthCookies, JdbcTemplate jdbc, TransactionTemplate tx, String webOrigin,
			OAuth2AuthorizedClientService clients, DiscordLinkService discord, OAuthSignupService signups) {
		this.signups = signups;
		this.clients = clients;
		this.discord = discord;
		this.users = users;
		this.sessions = sessions;
		this.cookies = cookies;
		this.oauthCookies = oauthCookies;
		this.jdbc = jdbc;
		this.tx = tx;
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
			User user = tx.execute(s -> findExisting(p));
			if (user == null) { // 처음 보는 소셜 계정 → 회원 종류 고르는 화면 (#154)
				joinHome((OAuth2AuthenticationToken) authentication, p); // 디스코드 공식 서버 입장은 지금처럼 로그인 직후 (#154)
				cookies.setOAuthSignup(res, signups.create(p, signupRole));
				res.sendRedirect(UriComponentsBuilder.fromUriString(webOrigin).path("/signup/social")
						.queryParamIfPresent("next", java.util.Optional.ofNullable(next)).encode().build().toUriString());
				return;
			}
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

	/** 이미 연결된 회원 · 같은 이메일 회원(연결). 처음 보는 사람이면 null → 가입 대기 (#154) */
	User findExisting(Profile p) {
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
			return null; // 3) 처음 → 가입 대기 (#154). 계정 · 연결은 POST /api/auth/oauth/signup 에서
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
