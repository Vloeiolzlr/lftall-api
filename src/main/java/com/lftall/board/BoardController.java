package com.lftall.board;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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
import com.lftall.board.BoardDtos.ApplyForm;
import com.lftall.board.BoardDtos.BoardGameData;
import com.lftall.board.BoardDtos.BoardPost;
import com.lftall.board.BoardDtos.BoardViewer;
import com.lftall.board.BoardDtos.Created;
import com.lftall.board.BoardDtos.PostForm;

/**
 * 대전 게시판 (#29) — 신청 수락(상대 구함 → 클랜대전)은 신청함 (#31, POST /api/inbox/{id}/accept)
 * GET    /api/board?game=&server=  → BoardPost[] (로그인 없이도, 경기 시각 안 지난 열린 글)
 * GET    /api/board/games          → BoardGameData[] (선수)
 * GET    /api/board/me             → BoardViewer (선수)
 * POST   /api/board                → { id } { game, kind, title, needs, startsAt, format, body, roster?, minTier? }
 * PATCH  /api/board/{id}           → 204 (작성자만, 종류 · 게임은 그대로)
 * POST   /api/board/{id}/close     → 204 (작성자만, 받은 대기 신청 CLOSED)
 * POST   /api/board/{id}/apply     → 204 { position?, message }
 * DELETE /api/board/{id}/apply     → 204 (수락 전 신청 취소)
 */
@RestController
public class BoardController {

	private final BoardService board;
	private final BoardPostService posts;
	private final BoardApplyService applies;

	public BoardController(BoardService board, BoardPostService posts, BoardApplyService applies) {
		this.board = board;
		this.posts = posts;
		this.applies = applies;
	}

	@GetMapping("/api/board")
	public List<BoardPost> list(@RequestParam(required = false) String game,
			@RequestParam(required = false) String server, @AuthenticationPrincipal AuthSession me) {
		return board.list(game, server, me);
	}

	@GetMapping("/api/board/games")
	@PreAuthorize("isAuthenticated()")
	public List<BoardGameData> games(@AuthenticationPrincipal AuthSession me) {
		return board.games(me);
	}

	@GetMapping("/api/board/me")
	@PreAuthorize("isAuthenticated()")
	public BoardViewer me(@AuthenticationPrincipal AuthSession me) {
		return board.me(me);
	}

	@PostMapping("/api/board")
	public Created create(@AuthenticationPrincipal AuthSession me, @RequestBody PostForm form) {
		return posts.create(me, form);
	}

	@PatchMapping("/api/board/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void update(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody PostForm form) {
		posts.update(id, me, form);
	}

	@PostMapping("/api/board/{id}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void close(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		posts.close(id, me);
	}

	@PostMapping("/api/board/{id}/apply")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void apply(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody(required = false) ApplyForm form) {
		applies.apply(id, me, form);
	}

	@DeleteMapping("/api/board/{id}/apply")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancelApply(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		applies.cancelApply(id, me);
	}

}
