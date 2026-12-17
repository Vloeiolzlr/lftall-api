package com.lftall.admin;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminDtos.AdminMe;
import com.lftall.auth.SessionService.AuthSession;

/** API.md "관리자" — 내 정보. 영역별 관리자 API 는 AdminReviewController · AdminMemberController · AdminPostingController · AdminSiteController. 관리자가 아니면 전부 404 (SecurityConfig + AdminService) */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

	private final AdminService admins;

	public AdminController(AdminService admins) {
		this.admins = admins;
	}

	@GetMapping("/me")
	public AdminMe me(@AuthenticationPrincipal AuthSession me) {
		return admins.me(me);
	}

}
