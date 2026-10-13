package com.lftall.account;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.AuthCookies;
import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletResponse;

/** API.md "설정" — 회원 탈퇴 (6-9, #53). 응답 모양 그대로 (void) */
@RestController
public class AccountController {

	private final WithdrawService withdrawals;
	private final AuthCookies cookies;

	public AccountController(WithdrawService withdrawals, AuthCookies cookies) {
		this.withdrawals = withdrawals;
		this.cookies = cookies;
	}

	/** 탈퇴 대기 → 바로 로그아웃 (세션 삭제 + 쿠키 지우기). 30일 뒤 개인정보 삭제 */
	@DeleteMapping("/api/me")
	@PreAuthorize("isAuthenticated()")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void withdraw(@AuthenticationPrincipal AuthSession me, HttpServletResponse res) {
		withdrawals.withdrawSelf(me.userId(), me.role());
		cookies.clear(res);
	}

}
