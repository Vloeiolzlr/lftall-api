package com.lftall.admin;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminAccountDtos.AcceptBody;
import com.lftall.admin.AdminAccountDtos.InviteInfo;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 관리자 초대 수락 (API.md 에 없던 주소, 2026-10-13 결정 #51). 로그인 전이라 /api/auth/admin 아래 (SecurityConfig 에서 열어 둠).
 * 메일 링크 {WEB_URL}/admin/invite?token=… 화면이 부름.
 * 1) GET  /api/auth/admin/invite?token=      → { name, email, level, expiresAt } (없음 404 INVITE_NOT_FOUND, 지남 410 INVITE_EXPIRED)
 * 2) POST /api/auth/admin/invite/accept      → 204 { token, password } — 그다음 관리자 로그인에서 인증 앱 등록 (setup=true)
 */
@RestController
@RequestMapping("/api/auth/admin/invite")
public class AdminInviteController {

	private final AdminAccountService accounts;

	public AdminInviteController(AdminAccountService accounts) {
		this.accounts = accounts;
	}

	@GetMapping
	public InviteInfo info(@RequestParam(required = false) String token) {
		return accounts.inviteInfo(token);
	}

	@PostMapping("/accept")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void accept(@Valid @RequestBody AcceptBody body, HttpServletRequest req) {
		accounts.accept(body.token(), body.password(), req.getRemoteAddr());
	}

}
