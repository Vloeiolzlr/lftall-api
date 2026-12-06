package com.lftall.player;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.ListSort;
import com.lftall.player.PlayerDtos.OffersBody;
import com.lftall.player.PlayerDtos.PlayerProfile;
import com.lftall.player.PlayerDtos.PlayerSummary;

/**
 * GET   /api/players              → PlayerSummary[] (선수 찾기 목록, 누구나. 최대 500줄, 필터는 화면에서)
 * GET   /api/players/{id}         → PlayerProfile (누구나. 연락처는 보는 사람에 따라 빠짐)
 * GET   /api/players/me           → 내 프로필 (API.md 에 없던 주소, 로그인 필요)
 * PATCH /api/players/{id}         → PlayerProfile (본인 PLAYER 만. {id} 자리에 me 도 됨)
 * PATCH /api/players/{id}/offers  → 204 { openToOffers }
 * GET   /api/players/{id}/matches 는 posting.PostingController
 */
@RestController
@RequestMapping("/api/players")
public class PlayerController {

	private final PlayerService players;

	public PlayerController(PlayerService players) {
		this.players = players;
	}

	// ?sort=latest(기본, 최근 수정순) · popular(조회수순)
	@GetMapping
	public List<PlayerSummary> list(@RequestParam(required = false) String sort) {
		return players.list(ListSort.parse(sort));
	}

	// 비로그인이면 me 는 null (GET 은 SecurityConfig 에서 열려 있음)
	@GetMapping("/{id}")
	public PlayerProfile get(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return players.get(id, me);
	}

	// PATCH 는 SecurityConfig 에서 로그인 필요 → me 는 항상 있음
	// 보낸 키 / 안 보낸 키를 구분하려고 Map 으로 받음 (null 을 보내면 지움)
	@PatchMapping("/{id}")
	public PlayerProfile update(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody Map<String, Object> body) {
		return players.update(id, me, body);
	}

	@PatchMapping("/{id}/offers")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void setOpenToOffers(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody OffersBody body) {
		players.setOpenToOffers(id, me, body.openToOffers());
	}

}
