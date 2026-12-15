package com.lftall.org;

import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.org.OrgDtos.OrgForm;
import com.lftall.org.OrgDtos.OrgListItem;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.org.OrgDtos.OrgSummary;
import com.lftall.org.OrgDtos.Page;
import com.lftall.org.OrgDtos.Saved;
import com.lftall.translate.Translated;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

/**
 * GET   /api/orgs       → Page<OrgListItem> (누구나 · ?game=&level=PRO|AMATEUR&q=&page=&size= · 7-12)
 * GET   /api/orgs/me    → OrgSummary (ORG 만 · verification 포함)
 * GET   /api/orgs/{id}  → OrgProfile (누구나. 연락처는 로그인해야 보임 · API.md 에 없던 주소, 수정 화면 초기값용)
 * POST  /api/orgs       → { orgId } (ORG 만 — 가입 때 만든 내 구단을 채움)
 * PATCH /api/orgs/{id}  → { orgId } (본인 구단만. {id} 자리에 me 도 됨)
 * 두 저장 모두 verify 가 BUSINESS · LEAGUE 면 인증 신청까지 함께
 * GET /api/orgs/me/postings 는 posting.PostingController
 */
@RestController
@RequestMapping("/api/orgs")
public class OrgController {

	private final OrgService orgs;
	private final TranslationService translations;

	public OrgController(OrgService orgs, TranslationService translations) {
		this.orgs = orgs;
		this.translations = translations;
	}

	@GetMapping
	public Page<OrgListItem> list(
			@RequestParam(required = false) String game,
			@RequestParam(required = false) String level,
			@RequestParam(required = false) String q,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		return orgs.list(game, level, q, page, size);
	}

	// GET 은 SecurityConfig 에서 열려 있음 → 비로그인이면 me 는 null (서비스에서 401)
	@GetMapping("/me")
	public OrgSummary me(@AuthenticationPrincipal AuthSession me) {
		return orgs.me(me);
	}

	// ?lang=en 이면 + translation { intro · sections.{i}.heading/body/items.{j} } (번역 켠 공고가 있는 구단만, #199)
	@GetMapping("/{id}")
	public Translated<OrgProfile> get(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String lang) {
		OrgProfile o = orgs.get(id, me);
		return translations.wrap(o, lang, Target.ORG, UUID.fromString(o.orgId()));
	}

	// POST · PATCH 는 로그인 필요 → me 는 항상 있음
	@PostMapping
	public Saved register(@AuthenticationPrincipal AuthSession me, @RequestBody OrgForm form) {
		return new Saved(orgs.register(me, form));
	}

	@PatchMapping("/{id}")
	public Saved update(@PathVariable String id, @AuthenticationPrincipal AuthSession me, @RequestBody OrgForm form) {
		return new Saved(orgs.update(id, me, form));
	}

}
