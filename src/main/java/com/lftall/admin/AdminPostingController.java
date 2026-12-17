package com.lftall.admin;

import static com.lftall.common.Ids.uuid;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.admin.AdminDtos.MemoBody;
import com.lftall.admin.PostingAdminDtos.AdminPosting;
import com.lftall.admin.PostingAdminDtos.CloseBody;
import com.lftall.admin.PostingAdminDtos.DeleteBody;
import com.lftall.admin.PostingAdminDtos.HideBody;
import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/** API.md "관리자" — 공고 관리. 관리자가 아니면 전부 404 (SecurityConfig + AdminService) */
@RestController
@RequestMapping("/api/admin")
public class AdminPostingController {

	private final AdminService admins;
	private final PostingAdminService postings;

	public AdminPostingController(AdminService admins, PostingAdminService postings) {
		this.admins = admins;
		this.postings = postings;
	}

	// ─────────── 공고 관리 (6-6) — {id} = 공고 id (AdminPosting.postingId) ───────────

	@GetMapping("/postings")
	public List<AdminPosting> postings(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String q, @RequestParam(required = false) String level,
			@RequestParam(required = false) String status) {
		admins.current(me);
		return postings.list(q, level, status);
	}

	@PostMapping("/postings/{id}/hide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void hidePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody HideBody body, HttpServletRequest req) {
		postings.hide(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@PostMapping("/postings/{id}/unhide")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void unhidePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody(required = false) MemoBody body, HttpServletRequest req) {
		postings.unhide(admins.current(me), uuid(id), body == null ? null : body.memo(), req.getRemoteAddr());
	}

	@PostMapping("/postings/{id}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void closePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody CloseBody body, HttpServletRequest req) {
		postings.close(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	@DeleteMapping("/postings/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deletePosting(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody DeleteBody body, HttpServletRequest req) {
		postings.delete(admins.current(me), uuid(id), body.memo(), req.getRemoteAddr());
	}

}
