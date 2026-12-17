package com.lftall.clan;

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
import com.lftall.clan.RecruitDtos.MyClanRole;
import com.lftall.clan.RecruitDtos.MyRecruitRow;
import com.lftall.clan.RecruitDtos.RecruitClanBrief;
import com.lftall.clan.RecruitDtos.RecruitDetail;
import com.lftall.clan.RecruitDtos.RecruitForm;
import com.lftall.clan.RecruitDtos.RecruitJoinForm;
import com.lftall.clan.RecruitDtos.RecruitListItem;
import com.lftall.clan.RecruitDtos.RecruitSaved;
import com.lftall.common.ListSort;

/**
 * 클랜원 모집 글 (#23)
 * GET    /api/clans/me/role                         → { role } (비로그인 · 클랜 없음이면 null)
 * GET    /api/clans/me/brief                        → RecruitClanBrief (클랜장 · 운영진, 아니면 404)
 * POST   /api/clans/{clanId}/recruits               → 201 { recruitId } (클랜장 · 운영진)
 * PATCH  /api/clans/{clanId}/recruits/{recruitId}   → { recruitId }
 * POST   /api/clans/{clanId}/recruits/{recruitId}/close → 204
 * DELETE /api/clans/{clanId}/recruits/{recruitId}   → 204
 * GET    /api/clans/{clanId}/recruits?status=ALL    → MyRecruitRow[] (클랜 관리 · 모집 글 탭)
 * GET    /api/recruits?game=&server=&act=&cond=&q=  → RecruitListItem[] (게시 중만, 최근 게시 순)
 * GET    /api/recruits/{id}                         → RecruitDetail (owner 가 아니면 게시 중인 글만)
 * POST   /api/recruits/{id}/join                    → 204 { interestGames, message } (선수, 디스코드 연결 필요)
 * DELETE /api/recruits/{id}/join                    → 204 (승인 전 취소)
 */
@RestController
public class RecruitController {

	private final RecruitService recruits;
	private final RecruitJoinService joins;

	public RecruitController(RecruitService recruits, RecruitJoinService joins) {
		this.recruits = recruits;
		this.joins = joins;
	}

	// GET 은 SecurityConfig 에서 열려 있음 → 비로그인이면 me 는 null
	@GetMapping("/api/clans/me/role")
	public MyClanRole role(@AuthenticationPrincipal AuthSession me) {
		return recruits.myRole(me);
	}

	@GetMapping("/api/clans/me/brief")
	public RecruitClanBrief brief(@AuthenticationPrincipal AuthSession me) {
		return recruits.brief(me);
	}

	@PostMapping("/api/clans/{clanId}/recruits")
	@ResponseStatus(HttpStatus.CREATED)
	public RecruitSaved create(@PathVariable String clanId, @AuthenticationPrincipal AuthSession me,
			@RequestBody RecruitForm form) {
		return new RecruitSaved(recruits.save(clanId, null, me, form));
	}

	@PatchMapping("/api/clans/{clanId}/recruits/{recruitId}")
	public RecruitSaved update(@PathVariable String clanId, @PathVariable String recruitId,
			@AuthenticationPrincipal AuthSession me, @RequestBody RecruitForm form) {
		return new RecruitSaved(recruits.save(clanId, recruitId, me, form));
	}

	@PostMapping("/api/clans/{clanId}/recruits/{recruitId}/close")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void close(@PathVariable String clanId, @PathVariable String recruitId,
			@AuthenticationPrincipal AuthSession me) {
		recruits.close(clanId, recruitId, me);
	}

	@DeleteMapping("/api/clans/{clanId}/recruits/{recruitId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@PathVariable String clanId, @PathVariable String recruitId,
			@AuthenticationPrincipal AuthSession me) {
		recruits.delete(clanId, recruitId, me);
	}

	@GetMapping("/api/clans/{clanId}/recruits")
	public List<MyRecruitRow> mine(@PathVariable String clanId, @AuthenticationPrincipal AuthSession me,
			@RequestParam(required = false) String status) {
		return recruits.mine(clanId, me, status);
	}

	@GetMapping("/api/recruits")
	public List<RecruitListItem> list(@RequestParam(required = false) String game,
			@RequestParam(required = false) String server, @RequestParam(required = false) String act,
			@RequestParam(required = false) String cond, @RequestParam(required = false) String q,
			@RequestParam(required = false) String sort) {
		return recruits.list(game, server, act, cond, q, ListSort.parse(sort));
	}

	@GetMapping("/api/recruits/{id}")
	public RecruitDetail get(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		return recruits.get(id, me);
	}

	// POST · DELETE 는 로그인 필요 → me 는 항상 있음
	@PostMapping("/api/recruits/{id}/join")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void join(@PathVariable String id, @AuthenticationPrincipal AuthSession me,
			@RequestBody RecruitJoinForm form) {
		joins.join(id, me, form);
	}

	@DeleteMapping("/api/recruits/{id}/join")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancelJoin(@PathVariable String id, @AuthenticationPrincipal AuthSession me) {
		joins.cancelJoin(id, me);
	}

}
