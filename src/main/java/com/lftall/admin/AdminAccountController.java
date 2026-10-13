package com.lftall.admin;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminAccountDtos.AdminAccount;
import com.lftall.admin.AdminAccountDtos.AdminCounts;
import com.lftall.admin.AdminAccountDtos.AdminDashboard;
import com.lftall.admin.AdminAccountDtos.AdminId;
import com.lftall.admin.AdminAccountDtos.AuditEntry;
import com.lftall.admin.AdminAccountDtos.InviteBody;
import com.lftall.admin.AdminAccountDtos.LevelBody;
import com.lftall.admin.AdminAccountDtos.NameBody;
import com.lftall.admin.AuditService.Query;
import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * API.md "관리자" 6-8 — 대시보드 · 사이드바 건수 · 이름 수정 (모든 관리자) / 관리자 계정 · 처리 기록 (SUPER 만).
 * OPERATOR · 비관리자는 404 (AdminService.requireSuper, SecurityConfig)
 */
@RestController
@RequestMapping("/api/admin")
public class AdminAccountController {

	private final AdminService admins;
	private final AdminAccountService accounts;
	private final AuditService audit;
	private final DashboardService dashboard;

	public AdminAccountController(AdminService admins, AdminAccountService accounts, AuditService audit,
			DashboardService dashboard) {
		this.admins = admins;
		this.accounts = accounts;
		this.audit = audit;
		this.dashboard = dashboard;
	}

	// ─────────── 모든 관리자 ───────────

	@GetMapping("/dashboard")
	public AdminDashboard dashboard(@AuthenticationPrincipal AuthSession me) {
		return dashboard.dashboard(admins.current(me));
	}

	/** BACKEND.md 6장 — 사이드바 배지 */
	@GetMapping("/counts")
	public AdminCounts counts(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return dashboard.counts();
	}

	/** 내 이름 바꾸기 (6-1 약속) */
	@PatchMapping("/me")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void rename(@AuthenticationPrincipal AuthSession me, @Valid @RequestBody NameBody body,
			HttpServletRequest req) {
		accounts.rename(admins.current(me), body.name(), req.getRemoteAddr());
	}

	// ─────────── 관리자 계정 (SUPER 만) — {id} = adminId ───────────

	@GetMapping("/admins")
	public List<AdminAccount> list(@AuthenticationPrincipal AuthSession me) {
		admins.requireSuper(me);
		return accounts.list();
	}

	@PostMapping("/admins/invite")
	@ResponseStatus(HttpStatus.CREATED)
	public AdminId invite(@AuthenticationPrincipal AuthSession me, @Valid @RequestBody InviteBody body,
			HttpServletRequest req) {
		return new AdminId(accounts.invite(admins.requireSuper(me), body, req.getRemoteAddr()).toString());
	}

	@PostMapping("/admins/{id}/invite/resend")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void resend(@AuthenticationPrincipal AuthSession me, @PathVariable String id, HttpServletRequest req) {
		accounts.resend(admins.requireSuper(me), uuid(id), req.getRemoteAddr());
	}

	@DeleteMapping("/admins/{id}/invite")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@AuthenticationPrincipal AuthSession me, @PathVariable String id, HttpServletRequest req) {
		accounts.cancel(admins.requireSuper(me), uuid(id), req.getRemoteAddr());
	}

	@PatchMapping("/admins/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void changeLevel(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody LevelBody body, HttpServletRequest req) {
		accounts.changeLevel(admins.requireSuper(me), uuid(id), body.level(), req.getRemoteAddr());
	}

	@PostMapping("/admins/{id}/enable")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void enable(@AuthenticationPrincipal AuthSession me, @PathVariable String id, HttpServletRequest req) {
		accounts.enable(admins.requireSuper(me), uuid(id), req.getRemoteAddr());
	}

	@PostMapping("/admins/{id}/disable")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void disable(@AuthenticationPrincipal AuthSession me, @PathVariable String id, HttpServletRequest req) {
		accounts.disable(admins.requireSuper(me), uuid(id), req.getRemoteAddr());
	}

	@PostMapping("/admins/{id}/reset-2fa")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void resetTwoFactor(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		accounts.resetTwoFactor(admins.requireSuper(me), uuid(id), req.getRemoteAddr());
	}

	// ─────────── 처리 기록 (SUPER 만) ───────────

	@GetMapping("/audit")
	public List<AuditEntry> audit(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String range, @RequestParam(required = false) String kind,
			@RequestParam(required = false) String actor, @RequestParam(required = false) String q) {
		admins.requireSuper(me);
		return audit.list(new Query(range, kind, actor, q));
	}

	/** → CSV 파일 (lftall-audit-2026-10-13.csv) */
	@GetMapping("/audit/export")
	public ResponseEntity<byte[]> export(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String range, @RequestParam(required = false) String kind,
			@RequestParam(required = false) String actor, @RequestParam(required = false) String q,
			HttpServletRequest req) {
		byte[] csv = audit.export(admins.requireSuper(me), new Query(range, kind, actor, q), req.getRemoteAddr());
		String file = "lftall-audit-" + LocalDate.now(AuditService.OFFICE) + ".csv";
		return ResponseEntity.ok()
				.contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
				.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file).build().toString())
				.body(csv);
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

}
