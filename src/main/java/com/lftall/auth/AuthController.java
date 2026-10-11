package com.lftall.auth;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.AuthDtos.AuthTokens;
import com.lftall.auth.AuthDtos.LoginBody;
import com.lftall.auth.AuthDtos.Me;
import com.lftall.auth.AuthDtos.RefreshBody;
import com.lftall.auth.AuthDtos.SignupBody;
import com.lftall.auth.AuthService.LoggedIn;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/** API.md "인증" + 로그아웃 · me (문서에 없던 주소, 2026-10-11 결정) */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private final AuthService auth;
	private final SessionService sessions;
	private final AuthCookies cookies;

	public AuthController(AuthService auth, SessionService sessions, AuthCookies cookies) {
		this.auth = auth;
		this.sessions = sessions;
		this.cookies = cookies;
	}

	@PostMapping("/signup")
	@ResponseStatus(HttpStatus.CREATED)
	public AuthTokens signup(@Valid @RequestBody SignupBody body, HttpServletRequest req, HttpServletResponse res) {
		return issue(auth.signup(body, userAgent(req), req.getRemoteAddr()), "email", res);
	}

	@PostMapping("/login")
	public AuthTokens login(@Valid @RequestBody LoginBody body, HttpServletRequest req, HttpServletResponse res) {
		return issue(auth.login(body.email(), body.password(), userAgent(req), req.getRemoteAddr()), "email", res);
	}

	/** 지금 세션을 새 토큰으로 바꿈. 바디의 refreshToken → 없으면 쿠키 · Bearer */
	@PostMapping("/refresh")
	public AuthTokens refresh(@RequestBody(required = false) RefreshBody body, HttpServletRequest req,
			HttpServletResponse res) {
		String old = (body != null && body.refreshToken() != null && !body.refreshToken().isBlank())
				? body.refreshToken()
				: AuthCookies.token(req).orElseThrow(ApiException::unauthorized);
		String token = sessions.rotate(old, userAgent(req), req.getRemoteAddr())
				.orElseThrow(ApiException::unauthorized);
		AuthSession s = sessions.resolve(token).orElseThrow(ApiException::unauthorized);
		return issue(new LoggedIn(token, auth.get(s.userId())), null, res);
	}

	/** 세션 삭제 + 쿠키 지우기. 로그인 안 했어도 204 (여러 번 눌러도 같은 결과) */
	@PostMapping("/logout")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void logout(HttpServletRequest req, HttpServletResponse res) {
		AuthCookies.token(req).ifPresent(sessions::revoke);
		cookies.clear(res);
	}

	@GetMapping("/me")
	@PreAuthorize("isAuthenticated()")
	public Me me(@AuthenticationPrincipal AuthSession me) {
		User user = auth.get(me.userId());
		return new Me(user.getRole(), auth.authUser(user, null));
	}

	/** provider: 이번에 로그인한 방식 (email · google · discord), refresh 면 null */
	private AuthTokens issue(LoggedIn in, String provider, HttpServletResponse res) {
		cookies.set(res, in.token(), in.user().getRole());
		return new AuthTokens(in.token(), in.token(), in.user().getRole(), auth.authUser(in.user(), provider));
	}

	private static String userAgent(HttpServletRequest req) {
		return req.getHeader(HttpHeaders.USER_AGENT);
	}

}
