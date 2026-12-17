package com.lftall.clan;

import static com.lftall.common.Ids.uuid;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.lftall.clan.ClanDtos.Record;
import com.lftall.clan.ClanRepository.ClanRow;
import com.lftall.clan.ClanRepository.TeamRow;
import com.lftall.clan.RecruitDtos.DetailTeam;
import com.lftall.clan.RecruitDtos.RecruitDetail;
import com.lftall.clan.RecruitDtos.RecruitImage;
import com.lftall.clan.RecruitRepository.RecruitRow;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;

import tools.jackson.databind.json.JsonMapper;

/** 클랜원 모집 글 상세 응답 · 사진 목록 · 클랜 팀 (운영 중 + 대신 만든 클랜 팀) · 리그 · 게임 로고 · 이 클랜의 글 찾기 (#23, #112) */
@Component
class RecruitViews {

	private static final String PLACING = "배치 중";

	private final RecruitRepository recruits;
	private final ClanRepository clans;
	private final JsonMapper json;

	RecruitViews(RecruitRepository recruits, ClanRepository clans, JsonMapper json) {
		this.recruits = recruits;
		this.clans = clans;
		this.json = json;
	}

	/** 상세 응답 — owner(클랜장 · 운영진)면 받은 신청 수도 */
	RecruitDetail detail(RecruitRow r, ClanRow c, long views, boolean owner, boolean pending) {
		List<TeamRow> teams = activeTeams(c.id());
		var detailTeams = teams.stream()
			.map(t -> new DetailTeam(Game.valueOf(t.game()).label(), t.server(), new Record(t.wins(), t.losses()),
					league(t), logo(t.game())))
			.toList();
		List<RecruitImage> images = images(r.imagesJson());
		RecruitImage first = images.isEmpty() ? null : images.getFirst();
		int founded = c.foundedYear() != null ? c.foundedYear() : c.createdAt().atZone(ZoneOffset.UTC).getYear();
		return new RecruitDetail(r.id().toString(), c.id().toString(), c.tag(), c.name(),
				labels(teams.stream().map(TeamRow::game).toList()),
				teams.stream().map(TeamRow::server).distinct().toList(), r.extraGames(), r.title(), r.activities(),
				r.conditions(), r.closesOn(), r.postedAt() != null ? r.postedAt() : r.createdAt(),
				c.status() == ClanStatus.APPROVED && !c.managed(), recruits.memberCount(c.id()), String.valueOf(founded),
				detailTeams, r.body(), images, first == null ? null : first.url(),
				first == null ? null : first.width(), first == null ? null : first.height(), views, owner,
				owner ? recruits.joinCount(r.id()) : null, pending, c.managed() ? true : null,
				c.managed() ? r.sourceUrl() : null, c.managed() ? c.externalJoinUrl() : null, c.logoUrl());
	}

	List<RecruitImage> images(String imagesJson) {
		return imagesJson == null ? List.of() : List.of(json.readValue(imagesJson, RecruitImage[].class));
	}

	/** 이 클랜의 글 (다른 클랜 글 · 지운 글은 404) */
	RecruitRow ownRecruit(ClanRow clan, String recruitId) {
		RecruitRow r = recruits.find(uuid(recruitId)).orElseThrow(ApiException::notFound);
		if (!r.clanId().equals(clan.id())) {
			throw ApiException.notFound();
		}
		return r;
	}

	/** 운영 중 팀 + 대신 만든 클랜 팀 (#112) */
	List<TeamRow> activeTeams(UUID clanId) {
		return clans.teams(clanId).stream().filter(t -> t.status() == TeamStatus.ACTIVE || t.status() == TeamStatus.MANAGED)
			.toList();
	}

	static List<String> labels(List<String> games) {
		var out = new ArrayList<String>();
		for (String g : games) {
			out.add(Game.valueOf(g).label());
		}
		return out;
	}

	/** 리그 — 아직 없으면 "배치 중", 대신 만든 클랜 팀은 null */
	static String league(TeamRow t) {
		if (t.status() == TeamStatus.MANAGED) {
			return null;
		}
		return t.league() == null ? PLACING : t.league();
	}

	/** 게임 로고 — 프론트 public/games 의 파일 (목업과 같은 경로) */
	static String logo(String game) {
		return switch (Game.valueOf(game)) {
			case OW2 -> "/games/ow2.png";
			case VAL -> "/games/valorant.svg";
			case LOL -> "/games/lol.png";
		};
	}

}
