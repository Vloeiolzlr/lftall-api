package com.lftall.clan;

import static com.lftall.common.Forms.max;
import static com.lftall.common.Forms.strip;
import static com.lftall.common.error.ApiException.invalid;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.clan.ClanDtos.DivisionForm;
import com.lftall.common.Codes.Game;
import com.lftall.common.error.ApiException;
import com.lftall.upload.OwnedUploads;
import com.lftall.upload.UploadPurpose;

/** 클랜 입력 검사 — 태그 · 게임 팀(부문) · 로고 (#225). 클랜 등록 · 대신 만든 클랜 · 클랜 설정이 같이 씀 */
@Component
class ClanForms {

	private static final Set<String> SERVERS = Set.of("KR", "ASIA", "NA");

	private final ClanRepository clans;
	private final OwnedUploads owned;

	ClanForms(ClanRepository clans, OwnedUploads owned) {
		this.clans = clans;
		this.owned = owned;
	}

	/** 409 ALREADY_IN_CLAN_GAME — 게임마다 클랜 1곳 (등록 · 게임 팀 추가 · 가입 신청 · 수락) */
	static ApiException inClanGame() {
		return new ApiException(HttpStatus.CONFLICT, "ALREADY_IN_CLAN_GAME", "이 게임은 이미 다른 클랜 팀에 속해 있습니다");
	}

	/** 태그: 영문 · 숫자 2~5자 (400 INVALID_CLAN_TAG) */
	static String tag(String v) {
		String tag = strip(v);
		if (tag == null || !tag.matches("^[A-Za-z0-9]{2,5}$")) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLAN_TAG", "태그는 영문 · 숫자 2~5자입니다");
		}
		return tag;
	}

	/**
	 * 로고 (#118): null(안 보냄)이면 그대로, "" 이면 지움, 바뀌었으면 이 회원이 CLAN_LOGO 로 올린 공개 파일인지 확인.
	 * 클랜 등록 · 대신 만든 클랜 · 클랜 설정(ClanManageService)이 같이 씀
	 */
	String logo(String url, String current, UUID userId) {
		if (url == null) {
			return current;
		}
		String u = max(url, 500, "logoUrl");
		if (u == null || u.equals(current)) {
			return u;
		}
		owned.requireOwnPublic(userId, UploadPurpose.CLAN_LOGO, u, "직접 올린 로고만 쓸 수 있습니다");
		return u;
	}

	static List<String[]> gameServers(List<DivisionForm> divisions) {
		return divisions.stream().map(d -> new String[] { d.game(), d.server() }).toList();
	}

	/** 게임 팀 1~3개, 게임은 겹치면 안 됨. 게임 · 서버는 코드로 바꿔 둠 */
	static List<DivisionForm> divisions(List<DivisionForm> divisions) {
		if (divisions == null || divisions.isEmpty()) {
			throw invalid("게임 팀(divisions)을 하나 이상 고르세요");
		}
		var games = new LinkedHashSet<String>();
		var out = new ArrayList<DivisionForm>();
		for (DivisionForm d : divisions) {
			if (d == null) {
				throw invalid("게임 팀(divisions)을 확인해 주세요");
			}
			String game = Game.parse(d.game()).orElseThrow(() -> invalid("게임(divisions.game)을 확인해 주세요")).name();
			String server = strip(d.server());
			if (server == null || !SERVERS.contains(server)) {
				throw invalid("서버(divisions.server)는 KR · ASIA · NA 중 하나입니다");
			}
			if (!games.add(game)) {
				throw invalid("같은 게임 팀을 두 번 만들 수 없습니다");
			}
			out.add(new DivisionForm(game, server));
		}
		return out;
	}

}
