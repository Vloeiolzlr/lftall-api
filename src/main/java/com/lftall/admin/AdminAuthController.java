package com.lftall.admin;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminDtos.AdminChallenge;
import com.lftall.admin.AdminDtos.AdminLoginBody;
import com.lftall.admin.AdminDtos.AdminVerifyBody;
import com.lftall.auth.AuthCookies;
import com.lftall.auth.AuthDtos.AuthTokens;
import com.lftall.auth.AuthDtos.AuthUser;
import com.lftall.auth.AuthService.LoggedIn;
import com.lftall.auth.User;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/**
 * 관리자 로그인 (API.md 에 없던 주소, 2026-10-12 결정 #37). /api/admin/** 는 비관리자에게 404 라서 /api/auth/admin 아래에 둠.
 * 1) POST /api/auth/admin/login  { email, password } → { challenge, setup, otpauthUrl? }
 * 2) POST /api/auth/admin/verify { challenge, code }  → 쿠키(lftall_role=ADMIN, 12시간) + AuthTokens (일반 로그인과 같은 모양)
 * 로그아웃 · refresh 는 일반 /api/auth/logout · refresh 그대로.
 */
@RestController
@RequestMapping("/api/auth/admin")
public class AdminAuthController {

	private final AdminAuthService auth;
	private final AuthCookies cookies;

	public AdminAuthController(AdminAuthService auth, AuthCookies cookies) {
		this.auth = auth;
		this.cookies = cookies;
	}

	@PostMapping("/login")
	public AdminChallenge login(@Valid @RequestBody AdminLoginBody body, HttpServletRequest req) {
		return auth.login(body.email(), body.password(), req.getRemoteAddr());
	}

	@PostMapping("/verify")
	public AuthTokens verify(@Valid @RequestBody AdminVerifyBody body, HttpServletRequest req, HttpServletResponse res) {
		LoggedIn in = auth.verify(body.challenge(), body.code(), req.getHeader(HttpHeaders.USER_AGENT),
				req.getRemoteAddr());
		User u = in.user();
		cookies.set(res, in.token(), u.getRole());
		return new AuthTokens(in.token(), in.token(), u.getRole(), new AuthUser(u.getDisplayName(), u.getEmail(), "email", null, null));
	}

}
