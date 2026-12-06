package com.lftall.posting;

import java.util.List;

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
import com.lftall.posting.PostingDtos.JobPosting;
import com.lftall.posting.PostingDtos.JobPostingDetail;
import com.lftall.posting.PostingDtos.Page;
import com.lftall.posting.PostingDtos.PostingForm;
import com.lftall.posting.PostingDtos.Saved;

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

	public PostingController(PostingService postings) {
		this.postings = postings;
	}

	@GetMapping("/api/postings")
	public Page<JobPosting> list(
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
			@RequestParam(defaultValue = "20") int size) {
		return postings.list(kind, level, game, position, region, type, status, q, ListSort.parse(sort), page, size);
	}

	@GetMapping("/api/postings/{id}")
	public JobPostingDetail get(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return postings.get(id, me);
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
		return postings.myPostings(me);
	}

	// 구단 공개 프로필 (/orgs/[id]) 의 공고 목록 — 누구나. /api/orgs/me/postings 가 먼저 잡힘
	@GetMapping("/api/orgs/{id}/postings")
	public List<JobPosting> orgPostings(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return postings.orgPostings(id, me);
	}

	@GetMapping("/api/players/{id}/matches")
	public List<JobPosting> matches(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return postings.matches(id, me);
	}

}
