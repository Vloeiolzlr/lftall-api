package com.lftall.admin;

import static com.lftall.common.Ids.uuid;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.site.BannerService;
import com.lftall.site.NoticeService;
import com.lftall.site.SiteDtos.AdminBanner;
import com.lftall.site.SiteDtos.AdminNotice;
import com.lftall.site.SiteDtos.NoticeId;
import com.lftall.site.SiteDtos.NoticeInput;
import com.lftall.site.SiteDtos.Reach;
import com.lftall.site.SiteDtos.SlotBody;
import com.lftall.upload.UploadController.UploadResult;
import com.lftall.upload.UploadService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/** API.md "관리자" — 배너 · 배너 이미지 업로드 · 서비스 공지. 관리자가 아니면 전부 404 (SecurityConfig + AdminService) */
@RestController
@RequestMapping("/api/admin")
public class AdminSiteController {

	private final AdminService admins;
	private final BannerService banners;
	private final UploadService uploads;
	private final NoticeService notices;

	public AdminSiteController(AdminService admins, BannerService banners, UploadService uploads, NoticeService notices) {
		this.admins = admins;
		this.banners = banners;
		this.uploads = uploads;
		this.notices = notices;
	}

	// ─────────── 배너 (6-7) — {slot} = hero · band · list ───────────

	@GetMapping("/banners")
	public Map<String, List<AdminBanner>> banners(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return banners.all();
	}

	@PutMapping("/banners/{slot}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void saveBannerSlot(@AuthenticationPrincipal AuthSession me, @PathVariable String slot,
			@Valid @RequestBody SlotBody body, HttpServletRequest req) {
		banners.save(admins.current(me), slot, body.items(), req.getRemoteAddr());
	}

	/** 배너 이미지 (multipart: file) → 201 { url } — 공개 버킷, PNG · JPG · WEBP 10MB */
	@PostMapping(path = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	public UploadResult uploadBanner(@AuthenticationPrincipal AuthSession me,
			@RequestParam(name = "file", required = false) MultipartFile file) {
		return new UploadResult(uploads.uploadBanner(admins.current(me).userId(), file));
	}

	// ─────────── 서비스 공지 (6-7) — {id} = 공지 id (AdminNotice.noticeId) ───────────

	@GetMapping("/notices")
	public List<AdminNotice> notices(@AuthenticationPrincipal AuthSession me) {
		admins.current(me);
		return notices.list();
	}

	@GetMapping("/notices/reach")
	public Reach noticeReach(@AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String audience) {
		admins.current(me);
		return notices.reach(audience);
	}

	@PostMapping("/notices")
	@ResponseStatus(HttpStatus.CREATED)
	public NoticeId createNotice(@AuthenticationPrincipal AuthSession me, @Valid @RequestBody NoticeInput body,
			HttpServletRequest req) {
		return notices.create(admins.current(me), body, req.getRemoteAddr());
	}

	@PutMapping("/notices/{id}")
	public NoticeId saveNoticeDraft(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody NoticeInput body, HttpServletRequest req) {
		return notices.saveDraft(admins.current(me), uuid(id), body, req.getRemoteAddr());
	}

	/** {id} 가 "new-…" 면 새 공지를 만들며 게시 */
	@PostMapping("/notices/{id}/publish")
	public NoticeId publishNotice(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			@Valid @RequestBody NoticeInput body, HttpServletRequest req) {
		return notices.publish(admins.current(me), id, body, req.getRemoteAddr());
	}

	@PostMapping("/notices/{id}/end")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void endNotice(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		notices.end(admins.current(me), uuid(id), req.getRemoteAddr());
	}

	@DeleteMapping("/notices/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void deleteNotice(@AuthenticationPrincipal AuthSession me, @PathVariable String id,
			HttpServletRequest req) {
		notices.delete(admins.current(me), uuid(id), req.getRemoteAddr());
	}

}
