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
import com.lftall.auth.AuthDtos.ForgotBody;
import com.lftall.auth.AuthDtos.LoginBody;
import com.lftall.auth.AuthDtos.Me;
import com.lftall.auth.AuthDtos.OAuthSignupBody;
import com.lftall.auth.AuthDtos.OAuthSignupInfo;
import com.lftall.auth.AuthDtos.RefreshBody;
import com.lftall.auth.AuthDtos.ResetBody;
import com.lftall.auth.AuthDtos.SignupBody;
import com.lftall.auth.AuthDtos.SignupCodeBody;
import com.lftall.auth.AuthService.LoggedIn;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/** API.md "인증" + 로그아웃 · me (문서에 없던 주소, 2026-10-11 결정) + 비밀번호 찾기 (7-11) + 소셜 첫 가입 (#154) */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private final AuthService auth;
	private final SessionService sessions;
	private final AuthCookies cookies;
	private final PasswordResetService resets;
	private final OAuthSignupService oauthSignups;

	public AuthController(AuthService auth, SessionService sessions, AuthCookies cookies,
			PasswordResetService resets, OAuthSignupService oauthSignups) {
		this.oauthSignups = oauthSignups;
		this.auth = auth;
		this.sessions = sessions;
		this.cookies = cookies;
		this.resets = resets;
	}

	@PostMapping("/signup")
	@ResponseStatus(HttpStatus.CREATED)
	public AuthTokens signup(@Valid @RequestBody SignupBody body, HttpServletRequest req, HttpServletResponse res) {
		return issue(auth.signup(body, userAgent(req), req.getRemoteAddr()), "email", res);
	}

	/** 가입 인증 코드 메일 (#104) — 1분에 한 번, 이미 가입된 이메일이면 409 */
	@PostMapping("/signup/code")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void signupCode(@Valid @RequestBody SignupCodeBody body) {
		auth.sendSignupCode(body.email(), body.locale());
	}

	/** 소셜 첫 가입 고르는 화면 (#154) — 쿠키 lftall_oauth_signup 의 대기. 없거나 30분 지났으면 404 */
	@GetMapping("/oauth/signup")
	public OAuthSignupInfo oauthSignupInfo(HttpServletRequest req) {
		OAuthSignupService.Pending p = pending(req);
		return new OAuthSignupInfo(p.provider(), p.email(), p.name(), p.role());
	}

	/** 소셜 첫 가입 마치기 (#154) — 회원 종류 · 이름 · 약관 → 세션 쿠키 + AuthTokens, 대기 쿠키는 지움 */
	@PostMapping("/oauth/signup")
	@ResponseStatus(HttpStatus.CREATED)
	public AuthTokens oauthSignup(@Valid @RequestBody OAuthSignupBody body, HttpServletRequest req,
			HttpServletResponse res) {
		OAuthSignupService.Pending p = pending(req);
		AuthTokens tokens = issue(auth.oauthSignup(p, body, userAgent(req), req.getRemoteAddr()),
				p.provider().toLowerCase(java.util.Locale.ROOT), res);
		cookies.clearOAuthSignup(res);
		return tokens;
	}

	private OAuthSignupService.Pending pending(HttpServletRequest req) {
		return AuthCookies.oauthSignupToken(req).flatMap(oauthSignups::find)
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OAUTH_SIGNUP_EXPIRED",
						"가입 시간이 지났어요. 구글 · 디스코드로 다시 시작해 주세요"));
	}

	@PostMapping("/login")
	public AuthTokens login(@Valid @RequestBody LoginBody body, HttpServletRequest req, HttpServletResponse res) {
		return issue(auth.login(body.email(), body.password(), body.emailCode(), userAgent(req), req.getRemoteAddr()), "email", res);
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

	/** 비밀번호 찾기 — 가입된 이메일이면 재설정 메일. 없는 이메일도 똑같이 204 (가입 여부 숨김) */
	@PostMapping("/password/forgot")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void forgot(@Valid @RequestBody ForgotBody body) {
		resets.forgot(body.email());
	}

	/** 메일 링크의 token 으로 새 비밀번호. 성공하면 모든 기기 로그아웃 → 화면은 로그인으로 보냄 */
	@PostMapping("/password/reset")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reset(@Valid @RequestBody ResetBody body, HttpServletResponse res) {
		resets.reset(body.token(), body.password());
		cookies.clear(res); // 이 브라우저 쿠키도 지움 (세션은 이미 끊김)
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
