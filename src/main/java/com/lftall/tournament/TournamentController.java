package com.lftall.tournament;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
import com.lftall.posting.PostingDtos.Page;
import com.lftall.tournament.TournamentDtos.Created;
import com.lftall.tournament.TournamentDtos.MyTournament;
import com.lftall.tournament.TournamentDtos.TournamentCard;
import com.lftall.tournament.TournamentDtos.TournamentDetail;
import com.lftall.tournament.TournamentDtos.TournamentForm;

/**
 * 대회 게시판 (#146)
 * GET   /api/tournaments?badge=&game=&excludeClosed=&page=&size= → Page<TournamentCard> (누구나)
 * GET   /api/tournaments/me            → MyTournament[] (로그인, 내가 올린 글 전부)
 * GET   /api/tournaments/{id}          → TournamentDetail (공개 글은 누구나, 아니면 등록자 · 관리자만)
 * POST  /api/tournaments               → 201 { id } (로그인한 회원 누구나, 관리자는 바로 승인)
 * PATCH /api/tournaments/{id}          → 204 (등록자만)
 * POST  /api/tournaments/{id}/cancel   → 204 (등록자만, "대회 취소" 표시)
 * GET 은 SecurityConfig 에서 열려 있음 → 비로그인이면 me 는 null. 나머지는 로그인 필요
 */
@RestController
public class TournamentController {

	private final TournamentService tournaments;

	public TournamentController(TournamentService tournaments) {
		this.tournaments = tournaments;
	}

	@GetMapping("/api/tournaments")
	public Page<TournamentCard> list(@RequestParam(required = false) String badge,
			@RequestParam(required = false) String game,
			@RequestParam(defaultValue = "false") boolean excludeClosed,
			@RequestParam(required = false) String sort,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer size) {
		return tournaments.list(badge, game, excludeClosed, ListSort.parse(sort), page, size);
	}

	@GetMapping("/api/tournaments/me")
	public List<MyTournament> mine(@AuthenticationPrincipal AuthSession me) {
		return tournaments.mine(me);
	}

	@GetMapping("/api/tournaments/{id}")
	public TournamentDetail get(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return tournaments.get(id, me);
	}

	@PostMapping("/api/tournaments")
	@ResponseStatus(HttpStatus.CREATED)
	public Created create(@AuthenticationPrincipal AuthSession me, @RequestBody TournamentForm form) {
		return tournaments.create(me, form);
	}

	@PatchMapping("/api/tournaments/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void update(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody TournamentForm form) {
		tournaments.update(id, me, form);
	}

	@PostMapping("/api/tournaments/{id}/cancel")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		tournaments.cancel(id, me);
	}

}
