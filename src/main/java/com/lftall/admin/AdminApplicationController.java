package com.lftall.admin;

import java.net.URI;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminApplicationDtos.AdminApplication;
import com.lftall.admin.AdminApplicationDtos.AdminApplicationDetail;
import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자 지원 내역 (#175) — 모든 관리자. 비관리자는 404 (SecurityConfig + admins.current)
 * GET /api/admin/applications?q=&status=    → AdminApplication[] (전체, 최근 지원순 200건, #177)
 * GET /api/admin/members/{id}/applications   → AdminApplication[] (그 회원이 낸 지원, 취소 포함)
 * GET /api/admin/postings/{id}/applications  → AdminApplication[] (그 공고의 지원자, 취소 포함)
 * GET /api/admin/applications/{id}           → AdminApplicationDetail (처리 기록 "지원서 열람")
 * GET /api/admin/applications/files/{id}     → 302 서명 URL (처리 기록 "지원서 첨부 열람")
 */
@RestController
@RequestMapping("/api/admin")
public class AdminApplicationController {

	private final AdminService admins;
	private final AdminApplicationService applications;

	public AdminApplicationController(AdminService admins, AdminApplicationService applications) {
		this.admins = admins;
		this.applications = applications;
	}

	@GetMapping("/applications")
	public List<AdminApplication> search(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String q, @RequestParam(required = false) String status) {
		admins.current(me);
		return applications.search(q, status);
	}

	@GetMapping("/members/{id}/applications")
	public List<AdminApplication> byMember(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return applications.byMember(id);
	}

	@GetMapping("/postings/{id}/applications")
	public List<AdminApplication> byPosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id) {
		admins.current(me);
		return applications.byPosting(id);
	}

	@GetMapping("/applications/{id}")
	public AdminApplicationDetail detail(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		return applications.detail(admins.current(me), id, req.getRemoteAddr());
	}

	@GetMapping("/applications/files/{id}")
	public ResponseEntity<Void> file(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		String url = applications.file(admins.current(me), id, req.getRemoteAddr());
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url)).build();
	}

}
