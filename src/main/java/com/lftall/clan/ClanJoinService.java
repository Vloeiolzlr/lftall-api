package com.lftall.clan;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.clan.ClanDtos.JoinForm;
import com.lftall.clan.ClanDtos.JoinRequest;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.clan.JoinRequestRepository.JoinRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;

/**
 * 클랜 가입 신청 · 취소 · 승인 · 거절 (2026-10-12 결정, #19)
 * - 신청은 디스코드를 연결한 선수만 (409 DISCORD_NOT_LINKED). 인증 클랜 · 운영 중 팀 · 모집 중인 팀만
 *   (모집을 닫았으면 409 TEAM_NOT_RECRUITING). 티어 · 포지션이 모집 조건에 못 미쳐도 막지 않음 (화면이 경고)
 * - 메시지 10~1000자. 게임마다 클랜 1곳 (409 ALREADY_IN_CLAN_GAME), 팀마다 대기 신청 1개 (409 JOIN_REQUEST_PENDING)
 * - 거절 · 취소 · 만료 뒤에는 바로 다시 신청 가능. 48시간 답이 없으면 CLOSED (JoinRequestExpireJob)
 * - 승인 · 거절은 클랜장 · 운영진만 (403 NOT_CLAN_STAFF). 승인하면 clan_members(MEMBER) + 팀 명단,
 *   그 사람이 같은 게임으로 다른 곳에 넣어 둔 대기 신청은 CLOSED
 * - 모집 글로 들어온 신청(#23)도 같은 승인 · 거절 API. 승인하면 clan_members(MEMBER) + 관심 게임 팀 명단
 *   (포지션 · 티어는 프로필 대표 게임과 같을 때만, 아니면 빈 값). 그 게임으로 다른 클랜에 있으면 409 ALREADY_IN_CLAN_GAME,
 *   이 클랜 그 팀에 이미 있으면 건너뜀. 관심 게임이 없으면 클랜원만
 * - 사이트 알림 (#33): 신청 → 클랜장 · 운영진, 승인 → 신청자, 거절 · 다른 곳 대기 신청 마감 → 신청자 (DM 은 5-2)
 * - 운영자가 대신 만든 클랜(#112)은 받을 클랜장이 없어서 사이트 안 신청을 막음 → 409 EXTERNAL_JOIN_ONLY (가입 링크로)
 */
@Service
public class ClanJoinService {

	private static final int MESSAGE_MIN = 10;
	private static final int MESSAGE_MAX = 1000;

	private final ClanRepository clans;
	private final JoinRequestRepository joins;
	private final ApplicationEventPublisher events;

	public ClanJoinService(ClanRepository clans, JoinRequestRepository joins, ApplicationEventPublisher events) {
		this.clans = clans;
		this.joins = joins;
		this.events = events;
	}

	/** POST /api/clans/{id}/join-requests */
	@Transactional
	public void send(String id, AuthSession viewer, JoinForm f) {
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
		}
		if (f == null) {
			throw invalid("가입 신청 내용을 보내 주세요");
		}
		String game = Game.parse(f.game()).orElseThrow(() -> invalid("게임(game)을 확인해 주세요")).name();
		String position = need(f.position(), 30, "포지션(position)");
		String tier = need(f.tier(), 30, "티어(tier)");
		String message = f.message() == null ? "" : f.message().strip();
		if (message.length() < MESSAGE_MIN || message.length() > MESSAGE_MAX) {
			throw invalid("메시지(message)는 " + MESSAGE_MIN + "~" + MESSAGE_MAX + "자입니다");
		}

		ClanRow clan = approvedClan(id);
		if (clan.managed()) {
			throw externalJoinOnly();
		}
		TeamRow team = clans.teams(clan.id()).stream()
			.filter(t -> t.game().equals(game) && "ACTIVE".equals(t.status()))
			.findFirst()
			.orElseThrow(() -> invalid("이 클랜에는 그 게임 팀이 없습니다"));
		UUID me = viewer.userId();
		if (!joins.discordLinked(me)) {
			throw new ApiException(HttpStatus.CONFLICT, "DISCORD_NOT_LINKED", "디스코드를 연결해야 가입 신청할 수 있습니다");
		}
		if (clans.inClanGame(me, game)) {
			throw inClanGame();
		}
		if (!team.recruitOpen()) {
			throw new ApiException(HttpStatus.CONFLICT, "TEAM_NOT_RECRUITING", "이 팀은 지금 클랜원을 모집하지 않습니다");
		}
		try {
			events.publishEvent(new RequestEvents.Received(
					joins.insert(clan.id(), team.id(), game, me, position, tier, message), me));
		}
		catch (DuplicateKeyException e) {
			throw new ApiException(HttpStatus.CONFLICT, "JOIN_REQUEST_PENDING", "이 팀에 대기 중인 가입 신청이 있습니다");
		}
	}

	/** DELETE /api/clans/{id}/join-requests/me — 이 클랜으로 보낸 대기 신청 취소. 없으면 404 */
	@Transactional
	public void cancel(String id, AuthSession viewer) {
		UUID clanId = uuid(id);
		if (joins.cancelMine(clanId, viewer.userId()) == 0) {
			throw ApiException.notFound();
		}
	}

	/** POST /api/clans/{id}/join-requests/{requestId}/approve | decline — 클랜장 · 운영진 */
	@Transactional
	public void decide(String id, String requestId, AuthSession viewer, boolean approve) {
		ClanRow clan = approvedClan(id);
		boolean staff = clans.roleOf(clan.id(), viewer.userId()).filter(r -> !"MEMBER".equals(r)).isPresent();
		if (!staff) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "클랜장 · 운영진만 처리할 수 있습니다");
		}
		JoinRow r = joins.lock(uuid(requestId), clan.id()).orElseThrow(ApiException::notFound);
		if (!r.pending()) {
			throw new ApiException(HttpStatus.CONFLICT, "REQUEST_NOT_PENDING", "이미 처리했거나 마감된 신청입니다");
		}
		UUID me = viewer.userId();
		if (!approve) {
			joins.decide(r.id(), "DECLINED");
			events.publishEvent(new RequestEvents.Closed(List.of(r.id()), me));
			return;
		}
		if (r.teamId() == null) {
			approveRecruitJoin(clan, r);
			events.publishEvent(new RequestEvents.Accepted(r.id(), me));
			return;
		}
		if (clans.inClanGame(r.fromUserId(), r.game())) {
			throw inClanGame();
		}
		clans.addMember(clan.id(), r.fromUserId());
		clans.insertTeamMember(r.teamId(), clan.id(), r.game(), r.fromUserId(), r.position(), r.tier());
		joins.decide(r.id(), "ACCEPTED");
		events.publishEvent(new RequestEvents.Accepted(r.id(), me));
		events.publishEvent(new RequestEvents.Closed(joins.closeOthersForGame(r.fromUserId(), r.game(), r.id()), me));
	}

	/** 모집 글 신청 승인 — 클랜원 + 관심 게임 팀 명단 */
	private void approveRecruitJoin(ClanRow clan, JoinRow r) {
		UUID user = r.fromUserId();
		List<TeamRow> teams = clans.teams(clan.id());
		var add = new ArrayList<TeamRow>();
		for (String game : r.interestGames()) {
			TeamRow team = teams.stream().filter(t -> t.game().equals(game) && "ACTIVE".equals(t.status())).findFirst()
				.orElse(null);
			if (team == null || joins.inThisClanGame(clan.id(), user, game)) {
				continue; // 그 사이 팀이 없어졌거나 이미 그 팀에 있음
			}
			if (clans.inClanGame(user, game)) {
				throw inClanGame();
			}
			add.add(team);
		}
		var profile = clans.player(user);
		clans.addMember(clan.id(), user);
		for (TeamRow team : add) {
			boolean mainGame = profile.map(p -> team.game().equals(p.game())).orElse(false);
			String position = mainGame && profile.get().position() != null ? profile.get().position() : "";
			String tier = mainGame && profile.get().tier() != null ? profile.get().tier() : "";
			clans.insertTeamMember(team.id(), clan.id(), team.game(), user, position, tier);
		}
		joins.decide(r.id(), "ACCEPTED");
		for (TeamRow team : add) {
			events.publishEvent(new RequestEvents.Closed(joins.closeOthersForGame(user, team.game(), r.id()), null));
		}
	}

	/** 클랜 프로필 requests — 대기 중인 신청 (클랜장 · 운영진에게만 보임). 모집 글 신청은 game 이 null */
	public List<JoinRequest> pending(UUID clanId) {
		return joins.pending(clanId).stream()
			.map(p -> new JoinRequest(p.id().toString(), p.playerId().toString(), p.nickname(), p.position(),
					p.tier(), p.createdAt(), p.message(), p.game() == null ? null : Game.valueOf(p.game()).label()))
			.toList();
	}

	// ─────────── 안쪽 ───────────

	/** 대신 만든 클랜(#112) — 클랜의 가입 링크(디스코드 · 카카오톡 오픈채팅)로만 */
	static ApiException externalJoinOnly() {
		return new ApiException(HttpStatus.CONFLICT, "EXTERNAL_JOIN_ONLY", "이 클랜은 클랜의 가입 링크로 들어가 주세요");
	}

	/** 인증 클랜만 (심사 중 · 반려 · 없는 클랜은 404) */
	private ClanRow approvedClan(String id) {
		ClanRow c = clans.findById(uuid(id)).orElseThrow(ApiException::notFound);
		if (!"APPROVED".equals(c.status())) {
			throw ApiException.notFound();
		}
		return c;
	}

	private static UUID uuid(String id) {
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

	private static String need(String v, int maxLength, String name) {
		String t = v == null ? "" : v.strip();
		if (t.isEmpty()) {
			throw invalid(name + " 을 입력해 주세요");
		}
		if (t.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
		return t;
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
	}

	private static ApiException inClanGame() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CLAN_GAME", "이 게임은 이미 다른 클랜 팀에 속해 있습니다");
	}

}
