package com.lftall.report;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.report.ReportDtos.MyReportStatus;
import com.lftall.report.ReportDtos.ReportBody;

import jakarta.validation.Valid;

/**
 * 신고 (#41) — API.md "신고" 의 사용자 쪽. 관리자 쪽은 AdminController
 * GET  /api/reports/mine?kind=&targetId= → { reported } (로그인 필요)
 * POST /api/reports                      → 204 { kind, targetId, reason, text }
 */
@RestController
@RequestMapping("/api/reports")
public class ReportController {

	private final ReportService reports;

	public ReportController(ReportService reports) {
		this.reports = reports;
	}

	// GET 은 SecurityConfig 에서 열려 있음 → 비로그인이면 서비스가 401
	@GetMapping("/mine")
	public MyReportStatus mine(@AuthenticationPrincipal AuthSession me, @RequestParam String kind,
			@RequestParam String targetId) {
		return reports.mine(me, kind, targetId);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void submit(@AuthenticationPrincipal AuthSession me, @Valid @RequestBody ReportBody body) {
		reports.submit(me, body);
	}

}
