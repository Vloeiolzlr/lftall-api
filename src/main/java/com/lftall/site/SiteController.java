package com.lftall.site;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.common.error.ApiException;
import com.lftall.site.SiteDtos.Notice;
import com.lftall.site.SiteDtos.PublicBanner;

/**
 * 로그인 없이 보는 배너 · 공지 (6-7, #49). GET /api/** 는 SecurityConfig 가 모두 허용
 * - GET /api/banners?slot=hero|band|list → 지금 노출 중인 배너 (노출 순서)
 * - GET /api/notices?kind= · /api/notices/{id} · /api/notices/pinned → 게시 중인 공지만 (없으면 404 → 프론트가 null)
 */
@RestController
public class SiteController {

	private final BannerService banners;
	private final NoticeService notices;

	public SiteController(BannerService banners, NoticeService notices) {
		this.banners = banners;
		this.notices = notices;
	}

	@GetMapping("/api/banners")
	public List<PublicBanner> banners(@RequestParam(required = false) String slot) {
		return banners.live(slot);
	}

	@GetMapping("/api/notices")
	public List<Notice> notices(@RequestParam(required = false) String kind) {
		return notices.published(kind);
	}

	// 경로가 /{id} 보다 먼저 맞도록 따로 둠 (Spring 은 글자 그대로인 경로를 먼저 고름)
	@GetMapping("/api/notices/pinned")
	public Notice pinned() {
		return notices.pinned();
	}

	@GetMapping("/api/notices/{id}")
	public Notice notice(@PathVariable String id) {
		try {
			return notices.published(UUID.fromString(id));
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

}
