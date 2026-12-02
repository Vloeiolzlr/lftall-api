package com.lftall.auth;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * OAuth 로그인 중간 상태(state · 돌아올 주소 · next)를 HttpSession 대신 쿠키에 10분 보관합니다.
 * 서버가 여러 대여도 동작하게 하려는 것. 쿠키는 HMAC 서명 — 서명이 맞을 때만 읽음 (위조 · 변조 방지).
 */
public class OAuthCookieRepository implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

	static final String REQUEST = "lftall_oauth";
	static final String NEXT = "lftall_oauth_next";
	static final String ROLE = "lftall_oauth_role";
	private static final Duration TTL = Duration.ofMinutes(10);

	private final byte[] secret;
	private final boolean secure;

	/** secret 이 비면 서버가 켜질 때 임의로 만듦 (서버 1대일 때만 OK → 운영은 OAUTH_COOKIE_SECRET 필수) */
	public OAuthCookieRepository(String secret, boolean secure) {
		if (secret == null || secret.isBlank()) {
			byte[] random = new byte[32];
			new SecureRandom().nextBytes(random);
			this.secret = random;
		}
		else {
			this.secret = secret.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
		this.secure = secure;
	}

	@Override
	public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest req) {
		String value = read(req, REQUEST);
		if (value == null) {
			return null;
		}
		int dot = value.lastIndexOf('.');
		if (dot < 0) {
			return null;
		}
		String payload = value.substring(0, dot);
		byte[] sig = Base64.getUrlDecoder().decode(value.substring(dot + 1));
		if (!MessageDigest.isEqual(sig, sign(payload))) {
			return null; // 서명 틀림 → 역직렬화하지 않음
		}
		try (var in = new ObjectInputStream(new ByteArrayInputStream(Base64.getUrlDecoder().decode(payload)))) {
			return (OAuth2AuthorizationRequest) in.readObject();
		}
		catch (IOException | ClassNotFoundException | ClassCastException e) {
			return null;
		}
	}

	@Override
	public void saveAuthorizationRequest(OAuth2AuthorizationRequest authRequest, HttpServletRequest req,
			HttpServletResponse res) {
		if (authRequest == null) {
			write(res, REQUEST, "", Duration.ZERO);
			return;
		}
		try (var bytes = new ByteArrayOutputStream(); var out = new ObjectOutputStream(bytes)) {
			out.writeObject(authRequest);
			out.flush();
			String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray());
			write(res, REQUEST, payload + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payload)), TTL);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		// /oauth2/authorization/google?next=/me/settings → 로그인 끝나고 돌아갈 화면
		String next = safeNext(req.getParameter("next"));
		write(res, NEXT, next == null ? "" : next, next == null ? Duration.ZERO : TTL);
		// /oauth2/authorization/google?role=HOST → 처음 가입할 때 고르는 화면의 처음 선택값 (#142, #154). 이미 가입한 회원은 무시
		User.Role role = safeRole(req.getParameter("role"));
		write(res, ROLE, role == null ? "" : role.name(), role == null ? Duration.ZERO : TTL);
	}

	@Override
	public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest req, HttpServletResponse res) {
		OAuth2AuthorizationRequest found = loadAuthorizationRequest(req);
		write(res, REQUEST, "", Duration.ZERO);
		return found;
	}

	/** 성공 · 실패 처리 후 next 쿠키 지우면서 값 돌려줌 */
	String takeNext(HttpServletRequest req, HttpServletResponse res) {
		String next = safeNext(read(req, NEXT));
		write(res, NEXT, "", Duration.ZERO);
		return next;
	}

	/** 성공 · 실패 처리 후 role 쿠키 지우면서 값 돌려줌 (#142) */
	User.Role takeRole(HttpServletRequest req, HttpServletResponse res) {
		User.Role role = safeRole(read(req, ROLE));
		write(res, ROLE, "", Duration.ZERO);
		return role;
	}

	/** 소셜 가입 고르는 화면의 처음 선택값: PLAYER · ORG · HOST (#154, 관리자 빼고). 그 밖은 null */
	public static User.Role safeRole(String role) {
		if (role == null) {
			return null;
		}
		return switch (role.strip().toUpperCase(java.util.Locale.ROOT)) {
			case "PLAYER" -> User.Role.PLAYER;
			case "ORG" -> User.Role.ORG;
			case "HOST" -> User.Role.HOST;
			default -> null;
		};
	}

	/** 프론트 session.ts safeNextPath 와 같은 규칙: 같은 사이트의 절대 경로만 (오픈 리다이렉트 방지) */
	public static String safeNext(String next) {
		if (next == null || next.isBlank() || next.length() > 500) {
			return null;
		}
		if (!next.startsWith("/") || next.startsWith("//") || next.contains("\\")) {
			return null;
		}
		return next;
	}

	private byte[] sign(String payload) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret, "HmacSHA256"));
			return mac.doFinal(payload.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String read(HttpServletRequest req, String name) {
		Cookie[] cookies = req.getCookies();
		if (cookies != null) {
			for (Cookie c : cookies) {
				if (name.equals(c.getName()) && !c.getValue().isBlank()) {
					return c.getValue();
				}
			}
		}
		return null;
	}

	private void write(HttpServletResponse res, String name, String value, Duration maxAge) {
		// Lax: 구글 · 디스코드에서 우리 콜백으로 돌아오는 건 최상위 GET 이동이라 쿠키가 실림
		ResponseCookie c = ResponseCookie.from(name, value).httpOnly(true).secure(secure).sameSite("Lax")
				.path("/").maxAge(maxAge).build();
		res.addHeader(HttpHeaders.SET_COOKIE, c.toString());
	}

}
