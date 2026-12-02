package com.lftall.auth;

import java.time.Duration;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 로그인 쿠키 두 개 (BACKEND.md 3장).
 * - lftall_session: 세션 토큰 (httpOnly · Secure · SameSite=Lax)
 * - lftall_role: PLAYER | ORG | ADMIN — 프론트 middleware 의 화면 분기용. 실제 권한은 서버가 세션으로 다시 확인
 */
@Component
public class AuthCookies {

	public static final String SESSION = "lftall_session";
	public static final String ROLE = "lftall_role";
	/** 소셜 첫 가입 대기 토큰 (#154) — 30분 */
	public static final String OAUTH_SIGNUP = "lftall_oauth_signup";

	private final boolean secure;
	private final String domain;

	public AuthCookies(@Value("${lftall.auth.cookie-secure:true}") boolean secure,
			@Value("${lftall.auth.cookie-domain:}") String domain) {
		this.secure = secure;
		this.domain = domain.isBlank() ? null : domain;
	}

	/** 로그인 · 가입 · refresh 성공 */
	public void set(HttpServletResponse res, String token, User.Role role) {
		add(res, SESSION, token, SessionService.ttl(role)); // 관리자는 12시간
		add(res, ROLE, role.name(), SessionService.ttl(role));
	}

	/** 로그아웃 — 같은 이름 · 경로로 Max-Age=0 */
	public void clear(HttpServletResponse res) {
		add(res, SESSION, "", Duration.ZERO);
		add(res, ROLE, "", Duration.ZERO);
	}

	/** 소셜 첫 가입 대기 (#154) */
	public void setOAuthSignup(HttpServletResponse res, String token) {
		add(res, OAUTH_SIGNUP, token, OAuthSignupService.TTL);
	}

	/** 가입을 마쳤거나 대기가 사라졌을 때 */
	public void clearOAuthSignup(HttpServletResponse res) {
		add(res, OAUTH_SIGNUP, "", Duration.ZERO);
	}

	public static Optional<String> oauthSignupToken(HttpServletRequest req) {
		Cookie[] cookies = req.getCookies();
		if (cookies != null) {
			for (Cookie c : cookies) {
				if (OAUTH_SIGNUP.equals(c.getName()) && !c.getValue().isBlank()) {
					return Optional.of(c.getValue());
				}
			}
		}
		return Optional.empty();
	}

	/** 쿠키 → 없으면 Authorization: Bearer (프론트가 쿠키로 옮기기 전까지 둘 다 받음) */
	public static Optional<String> token(HttpServletRequest req) {
		Cookie[] cookies = req.getCookies();
		if (cookies != null) {
			for (Cookie c : cookies) {
				if (SESSION.equals(c.getName()) && !c.getValue().isBlank()) {
					return Optional.of(c.getValue());
				}
			}
		}
		String auth = req.getHeader(HttpHeaders.AUTHORIZATION);
		if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
			String t = auth.substring(7).trim();
			return t.isEmpty() ? Optional.empty() : Optional.of(t);
		}
		return Optional.empty();
	}

	private void add(HttpServletResponse res, String name, String value, Duration maxAge) {
		ResponseCookie cookie = ResponseCookie.from(name, value)
				.httpOnly(true)
				.secure(secure)
				.sameSite("Lax")
				.path("/")
				.domain(domain)
				.maxAge(maxAge)
				.build();
		res.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
	}

}
