package com.lftall.org;

import java.util.List;

import org.springframework.stereotype.Component;

import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.org.OrgDtos.OrgLink;
import com.lftall.org.OrgDtos.OrgProfile;
import com.lftall.org.OrgDtos.OrgSection;
import com.lftall.org.OrgRepository.OrgData;

import tools.jackson.databind.json.JsonMapper;

/** 구단 응답 만들기 (#225) — 공개 프로필 · 관리자 화면이 같이 씀. 값은 화면 표시값 (게임 "오버워치 2") */
@Component
class OrgViews {

	private final JsonMapper json;

	OrgViews(JsonMapper json) {
		this.json = json;
	}

	/** showContact = 로그인했으면 디스코드 · 이메일 */
	OrgProfile profile(OrgData o, boolean showContact) {
		return new OrgProfile(o.id.toString(), o.name, o.verified, o.level,
				o.games.isEmpty() ? null : Game.valueOf(o.games.get(0)).label(), gameLabels(o), o.region, o.founded, o.league,
				o.rosterSize, o.staffSize, o.intro, showContact ? o.discord : null, showContact ? o.email : null,
				o.logoUrl, List.of(json.readValue(o.sectionsJson, OrgSection[].class)),
				List.of(json.readValue(o.linksJson, OrgLink[].class)), o.managed ? true : null);
	}

	static List<String> gameLabels(OrgData o) {
		return o.games.stream().map(g -> Game.valueOf(g).label()).toList();
	}

}
