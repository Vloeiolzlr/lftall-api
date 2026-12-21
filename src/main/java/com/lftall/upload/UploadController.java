package com.lftall.upload;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.lftall.auth.SessionService.AuthSession;

import jakarta.servlet.http.HttpServletRequest;

/**
 * POST /api/uploads (multipart: file · purpose) → 201 { url }
 * POST /api/uploads/guest (multipart: file · purpose=APPLY_FILE) → 201 { url } — 비회원 지원서 파일, 로그인 없이 (#231)
 * GET  /api/admin/uploads/{id} → 302 서명 URL (관리자만. 아니면 SecurityConfig 가 404)
 */
@RestController
public class UploadController {

	public record UploadResult(String url) {
	}

	private final UploadService uploads;

	public UploadController(UploadService uploads) {
		this.uploads = uploads;
	}

	// 로그인 확인은 SecurityConfig (GET 아닌 /api/** 는 로그인 필요)
	@PostMapping(path = "/api/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	public UploadResult upload(@AuthenticationPrincipal AuthSession me,
			@RequestParam(name = "purpose", required = false) String purpose,
			@RequestParam(name = "file", required = false) MultipartFile file) {
		return new UploadResult(uploads.upload(me.userId(), purpose, file));
	}

	@PostMapping(path = "/api/uploads/guest", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	public UploadResult uploadGuest(@RequestParam(name = "purpose", required = false) String purpose,
			@RequestParam(name = "file", required = false) MultipartFile file, HttpServletRequest req) {
		return new UploadResult(uploads.uploadGuest(req.getRemoteAddr(), purpose, file)); // 웹 프록시 뒤 실제 IP
	}

	@GetMapping("/api/admin/uploads/{id}")
	public ResponseEntity<Void> open(@PathVariable UUID id) {
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(uploads.signedUrl(id))).build();
	}

}
