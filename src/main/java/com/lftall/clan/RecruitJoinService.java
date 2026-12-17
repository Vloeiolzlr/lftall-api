package com.lftall.clan;

import static com.lftall.common.Ids.uuid;
import static com.lftall.common.error.ApiException.invalid;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.clan.RecruitDtos.RecruitJoinForm;
import com.lftall.clan.RecruitRepository.RecruitRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.inbox.RequestEvents;

/**
 * 모집 글 가입 신청 (#23) — 선수 · 디스코드 연결 필수 (409 DISCORD_NOT_LINKED), 이미 그 클랜 클랜원이면 409 ALREADY_CLAN_MEMBER,
 * 글마다 대기 신청 1개 (409 JOIN_REQUEST_PENDING), interestGames 는 그 클랜 팀 게임 중에서, 한마디 0~150자.
 * 대신 만든 클랜 글은 409 EXTERNAL_JOIN_ONLY. 승인 · 거절은 기존 가입 신청 API (ClanJoinService)
 */
@Service
public class RecruitJoinService {

	private static final int MESSAGE_MAX = 150;

	private final RecruitRepository recruits;
	private final ClanRepository clans;
	private final JoinRequestRepository joins;
	private final RecruitViews views;
	private final ApplicationEventPublisher events;

	public RecruitJoinService(RecruitRepository recruits, ClanRepository clans, JoinRequestRepository joins,
			RecruitViews views, ApplicationEventPublisher events) {
		this.recruits = recruits;
		this.clans = clans;
		this.joins = joins;
		this.views = views;
		this.events = events;
	}

	/** POST /api/recruits/{id}/join — 신청함에 JOIN + recruitId, 받는 쪽에 신청자 디스코드 공개 */
	@Transactional
	public void join(String id, AuthSession viewer, RecruitJoinForm f) {
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
		}
		RecruitRow r = recruits.find(uuid(id)).orElseThrow(ApiException::notFound);
		ClanRow c = clans.findById(r.clanId()).orElseThrow(ApiException::notFound);
		if (r.status() == RecruitStatus.DRAFT || r.hidden() || c.status() != ClanStatus.APPROVED) {
			throw ApiException.notFound();
		}
		if (c.managed()) {
			throw ClanJoinService.externalJoinOnly();
		}
		if (r.status() == RecruitStatus.CLOSED) {
			throw new ApiException(HttpStatus.CONFLICT, "RECRUIT_CLOSED", "마감된 모집 글입니다");
		}
		if (f == null) {
			throw invalid("가입 신청 내용을 보내 주세요");
		}
		String message = f.message() == null ? "" : f.message().strip();
		if (message.length() > MESSAGE_MAX) {
			throw invalid("한마디(message)는 " + MESSAGE_MAX + "자까지입니다");
		}
		Set<String> clanGames = new LinkedHashSet<>(views.activeTeams(c.id()).stream().map(TeamRow::game).toList());
		var interest = new LinkedHashSet<String>();
		for (String g : f.interestGames() == null ? List.<String>of() : f.interestGames()) {
			String code = Game.parse(g).map(Game::name).filter(clanGames::contains)
				.orElseThrow(() -> invalid("관심 게임(interestGames)은 이 클랜 팀 게임 중에서 고르세요"));
			interest.add(code);
		}

		UUID me = viewer.userId();
		if (!joins.discordLinked(me)) {
			throw new ApiException(HttpStatus.CONFLICT, "DISCORD_NOT_LINKED", "디스코드를 연결해야 가입 신청할 수 있습니다");
		}
		if (clans.roleOf(c.id(), me).isPresent()) {
			throw new ApiException(HttpStatus.CONFLICT, "ALREADY_CLAN_MEMBER", "이미 이 클랜의 클랜원입니다");
		}
		var profile = clans.player(me);
		String position = profile.map(ClanRepository.Player::position).orElse("");
		String tier = profile.map(ClanRepository.Player::tier).orElse("");
		try {
			events.publishEvent(new RequestEvents.Received(
					joins.insertRecruit(c.id(), r.id(), me, position, tier, message, List.copyOf(interest)), me));
		}
		catch (DuplicateKeyException e) {
			throw new ApiException(HttpStatus.CONFLICT, "JOIN_REQUEST_PENDING", "이 모집 글에 대기 중인 가입 신청이 있습니다");
		}
	}

	/** DELETE /api/recruits/{id}/join — 승인 전 취소. 대기 신청이 없으면 404 */
	@Transactional
	public void cancelJoin(String id, AuthSession viewer) {
		if (joins.cancelMineForRecruit(uuid(id), viewer.userId()) == 0) {
			throw ApiException.notFound();
		}
	}

}
