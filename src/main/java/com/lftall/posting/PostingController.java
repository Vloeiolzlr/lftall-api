package com.lftall.posting;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.ListSort;
import com.lftall.common.error.ApiException;
import com.lftall.common.text.RichText;
import com.lftall.posting.PostingDtos.JobPosting;
import com.lftall.posting.PostingDtos.JobPostingDetail;
import com.lftall.posting.PostingDtos.Page;
import com.lftall.posting.PostingDtos.PostingForm;
import com.lftall.posting.PostingDtos.Saved;
import com.lftall.translate.Translated;
import com.lftall.translate.Translated.Translation;
import com.lftall.translate.TranslationRepository.Target;
import com.lftall.translate.TranslationService;

/**
 * GET    /api/postings?{필터}&page=&size=  → Page<JobPosting> (누구나)
 * GET    /api/postings/{id}               → JobPostingDetail (누구나. 연락처는 로그인해야 보임)
 * POST   /api/postings                    → 201 { postingId } (ORG 만)
 * PATCH  /api/postings/{id}               → { postingId } (올린 구단만)
 * DELETE /api/postings/{id}               → 204 (올린 구단만, 지원 내역도 삭제)
 * PATCH  /api/postings/{id}/close · reopen → 204 (올린 구단만)
 * GET    /api/orgs/me/postings            → JobPosting[] (내 공고 전체, 마감 포함)
 * GET    /api/players/{id}/matches        → JobPosting[] (이 선수 조건에 맞는 모집 중 공고)
 * GET 은 SecurityConfig 에서 열려 있음 → 비로그인이면 me 는 null. 나머지는 로그인 필요 → me 는 항상 있음
 */
@RestController
public class PostingController {

	private final PostingService postings;
	private final PostingQueryService queries;
	private final TranslationService translations;

	public PostingController(PostingService postings, PostingQueryService queries, TranslationService translations) {
		this.postings = postings;
		this.queries = queries;
		this.translations = translations;
	}

	/** ?lang=en 이면 번역 켠 공고에 translation { title · employmentDetail · description } (#199) */
	@GetMapping("/api/postings")
	public Page<Translated<JobPosting>> list(
			@RequestParam(required = false) String kind,
			@RequestParam(required = false) String level,
			@RequestParam(required = false) String game,
			@RequestParam(required = false) String position,
			@RequestParam(required = false) String region,
			@RequestParam(required = false) String type,
			@RequestParam(required = false) String status,
			@RequestParam(required = false) String q,
			@RequestParam(required = false) String sort,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size,
			@RequestParam(required = false) String lang) {
		Page<JobPosting> p = queries.list(kind, level, game, position, region, type, status, q, ListSort.parse(sort),
				page, size);
		return new Page<>(cards(p.content(), lang), p.page(), p.size(), p.totalElements());
	}

	/** ?lang=en 이면 번역본 전체 + description (#199). 글쓴이 수정 화면은 lang 없이 부름 */
	@GetMapping("/api/postings/{id}")
	public Translated<JobPostingDetail> get(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String lang) {
		JobPostingDetail d = queries.get(id, me);
		if (!Translated.wantsEn(lang)) {
			return new Translated<>(d, null);
		}
		Translation t = translations.translation(Target.POSTING, UUID.fromString(d.postingId()));
		return new Translated<>(d, t == null ? null : new Translation(t.lang(), true, withDescription(t.fields(), true)));
	}

	@PostMapping("/api/postings")
	@ResponseStatus(HttpStatus.CREATED)
	public Saved create(@AuthenticationPrincipal AuthSession me, @RequestBody PostingForm body) {
		return postings.create(body, me);
	}

	@PatchMapping("/api/postings/{id}")
	public Saved update(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody PostingForm body) {
		return postings.update(id, body, me);
	}

	@DeleteMapping("/api/postings/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		postings.delete(id, me);
	}

	@PatchMapping("/api/postings/{id}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void close(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		postings.close(id, me);
	}

	@PatchMapping("/api/postings/{id}/reopen")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reopen(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		postings.reopen(id, me);
	}

	// GET 이지만 로그인 필요 — 비로그인이면 401
	@GetMapping("/api/orgs/me/postings")
	public List<JobPosting> myPostings(@AuthenticationPrincipal AuthSession me) {
		if (me == null) {
			throw ApiException.unauthorized();
		}
		return queries.myPostings(me);
	}

	// 구단 공개 프로필 (/orgs/[id]) 의 공고 목록 — 누구나. /api/orgs/me/postings 가 먼저 잡힘
	@GetMapping("/api/orgs/{id}/postings")
	public List<Translated<JobPosting>> orgPostings(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String lang) {
		return cards(queries.orgPostings(id, me), lang);
	}

	/** 목록 카드: 제목 · 기타 고용형태 · 카드 설명만 */
	private List<Translated<JobPosting>> cards(List<JobPosting> list, String lang) {
		if (!Translated.wantsEn(lang)) {
			return list.stream().map(j -> new Translated<>(j, (Translation) null)).toList();
		}
		Map<UUID, Map<String, String>> all = translations.texts(Target.POSTING,
				list.stream().map(j -> UUID.fromString(j.postingId())).toList());
		return list.stream().map(j -> {
			Map<String, String> f = all.get(UUID.fromString(j.postingId()));
			return new Translated<>(j, f == null ? null
					: new Translation(TranslationService.EN, true, withDescription(f, false)));
		}).toList();
	}

	/**
	 * 카드 설명(description) = 번역된 첫 문단 블록 앞 200자 (원문과 같은 규칙, PostingService.fill).
	 * all = false 면 목록용으로 제목 · 기타 고용형태 · 설명만 남김
	 */
	static Map<String, String> withDescription(Map<String, String> fields, boolean all) {
		Map<String, String> out = new LinkedHashMap<>();
		if (all) {
			out.putAll(fields);
		} else {
			if (fields.containsKey("title")) {
				out.put("title", fields.get("title"));
			}
			if (fields.containsKey("employmentDetail")) {
				out.put("employmentDetail", fields.get("employmentDetail"));
			}
		}
		fields.entrySet().stream()
				.filter(e -> e.getKey().matches("sections\\.\\d+\\.body"))
				.min(Comparator.comparingInt(e -> Integer.parseInt(e.getKey().split("\\.")[1])))
				.ifPresent(e -> out.put("description", RichText.preview(e.getValue(), 200)));
		return out;
	}

	@GetMapping("/api/players/{id}/matches")
	public List<JobPosting> matches(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return queries.matches(id, me);
	}

}
