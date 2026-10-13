package com.lftall.clan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.clan.ClanDtos.DiscordServerCheck;
import com.lftall.clan.ClanDtos.DivisionForm;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.MemberRow;
import com.lftall.clan.ClanRepository.Player;
import com.lftall.clan.ClanRepository.TeamMemberRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;

import tools.jackson.databind.json.JsonMapper;

/**
 * 클랜 게임 팀 추가 신청 (2026-10-13 결정, #55)
 * - POST /api/clans/{id}/divisions { game, server } — 인증 클랜의 클랜장만 (403 NOT_CLAN_LEADER)
 * - 바로 시작하지 않고 관리자 심사(ADD_TEAM). 승인 · 반려는 ClanReviewService (#39) 가 처리
 * - 심사 중인 팀은 승인 전까지 클랜 프로필 · 찾기 · 관리 화면에 안 보임 (ClanRepository.teams)
 * - 클랜장은 새 팀 팀장 + 명단에 들어감 (등록 때와 같음). 그 게임에서 다른 클랜 팀이면 409 ALREADY_IN_CLAN_GAME
 * - 이미 있는 게임 409 TEAM_EXISTS · 대기 심사가 있으면 409 CLAN_REVIEW_PENDING
 * - 디스코드 서버는 봇으로 다시 확인해서 심사 자료로 남김 (조건 판단은 관리자)
 */
@Service
public class ClanDivisionService {

	private static final Set<String> SERVERS = Set.of("KR", "ASIA", "NA");

	private final ClanRepository clans;
	private final DiscordServerChecker discord;
	private final JsonMapper json;

	public ClanDivisionService(ClanRepository clans, DiscordServerChecker discord, JsonMapper json) {
		this.clans = clans;
		this.discord = discord;
		this.json = json;
	}

	@Transactional
	public void add(String id, AuthSession viewer, DivisionForm f) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		ClanRow clan = clans.findById(uuid(id)).filter(c -> "APPROVED".equals(c.status()))
			.orElseThrow(ApiException::notFound);
		UUID me = viewer.userId();
		if (!me.equals(clan.leaderUserId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_LEADER", "클랜장만 게임 팀을 추가할 수 있습니다");
		}
		if (f == null) {
			throw invalid("게임 팀 정보를 보내 주세요");
		}
		String game = Game.parse(f.game()).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
		String server = f.server() == null ? null : f.server().strip();
		if (server == null || !SERVERS.contains(server)) {
			throw invalid("서버(server)는 KR · ASIA · NA 중 하나입니다");
		}

		if (clans.reviewPending(clan.id())) {
			throw reviewPending();
		}
		if (clans.hasTeam(clan.id(), game)) {
			throw teamExists();
		}
		if (clans.inClanGame(me, game)) {
			throw inClanGame();
		}
		DiscordServerCheck check = discord.check(clan.discordServerId(), me)
			.orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "DISCORD_SERVER_NOT_FOUND",
					"봇이 들어가 있는 디스코드 서버를 찾을 수 없습니다"));
		Player leader = clans.player(me).orElseThrow(ApiException::notFound);

		var teams = existingTeams(clan.id()); // ClanTeamApplication[] — 운영 중 팀은 existing
		try {
			UUID teamId = clans.insertTeam(clan.id(), game, server, me); // PENDING — 승인되면 ACTIVE
			boolean mainGame = game.equals(leader.game());
			String position = mainGame && leader.position() != null ? leader.position() : "";
			String tier = mainGame && leader.tier() != null ? leader.tier() : "";
			clans.insertTeamMember(teamId, clan.id(), game, me, position, tier);
			var team = new LinkedHashMap<String, Object>();
			team.put("game", Game.valueOf(game).label());
			team.put("server", server);
			team.put("lead", leader.nickname());
			team.put("members", 1);
			team.put("roster", List.of(List.of(leader.nickname(), position, tier)));
			teams.add(team);
			clans.insertReview(clan.id(), "ADD_TEAM", json.writeValueAsString(teams), json.writeValueAsString(check),
					me);
		}
		catch (DuplicateKeyException e) { // 확인과 저장 사이에 다른 요청이 먼저 씀
			String m = String.valueOf(e.getMessage());
			if (m.contains("uq_clan_reviews_pending")) {
				throw reviewPending();
			}
			if (m.contains("clan_team_members")) {
				throw inClanGame();
			}
			throw teamExists();
		}
	}

	/** 지금 운영 중인 팀 — 관리자 화면에서 "기존 팀" 으로 보임 */
	private List<Map<String, Object>> existingTeams(UUID clanId) {
		Map<UUID, String> names = new LinkedHashMap<>();
		for (MemberRow m : clans.members(clanId)) {
			names.put(m.playerId(), m.nickname());
		}
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (TeamMemberRow tm : clans.teamMembers(clanId)) {
			counts.merge(tm.game(), 1, Integer::sum);
		}
		var out = new ArrayList<Map<String, Object>>();
		for (TeamRow t : clans.teams(clanId)) {
			var team = new LinkedHashMap<String, Object>();
			team.put("game", Game.valueOf(t.game()).label());
			team.put("server", t.server());
			team.put("lead", names.getOrDefault(t.leadPlayerId(), ""));
			team.put("members", counts.getOrDefault(t.game(), 0));
			team.put("existing", true);
			out.add(team);
		}
		return out;
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException | NullPointerException e) {
			throw ApiException.notFound();
		}
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static ApiException reviewPending() {
		return new ApiException(HttpStatus.CONFLICT, "CLAN_REVIEW_PENDING", "이미 심사를 기다리는 신청이 있습니다");
	}

	private static ApiException teamExists() {
		return new ApiException(HttpStatus.CONFLICT, "TEAM_EXISTS", "이미 있는 게임 팀입니다");
	}

	private static ApiException inClanGame() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CLAN_GAME", "이 게임은 이미 다른 클랜 팀에 속해 있습니다");
	}

}
