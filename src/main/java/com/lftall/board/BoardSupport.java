package com.lftall.board;

import static com.lftall.common.error.ApiException.invalid;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.auth.User;
import com.lftall.board.BoardRepository.ProfileRow;
import com.lftall.board.BoardRepository.TeamRow;
import com.lftall.common.Codes.Region;
import com.lftall.common.error.ApiException;
import com.lftall.war.WarRules;
import com.lftall.war.WarRules.Rules;

import tools.jackson.databind.json.JsonMapper;

/** 대전 게시판 공통 — 게시판 리그 · 승강전 조건 · 프로필 포지션별 티어 · 선수만 · 서버 · 글자 길이 (BoardService · BoardPostService · BoardApplyService 가 같이 씀) */
@Component
class BoardSupport {

	private static final int FIELD_MAX = 30;
	private static final int PROMO_MIN_TEAMS = 10;

	private final BoardRepository board;
	private final JsonMapper json;

	BoardSupport(BoardRepository board, JsonMapper json) {
		this.board = board;
		this.json = json;
	}

	/** 게시판 리그 — 배치 중이면 명단 평균 티어 (없으면 가장 아래 리그) */
	String boardLeague(TeamRow t) {
		if (t.league() != null) {
			return t.league();
		}
		Rules r = WarRules.of(t.game());
		int idx = WarRules.averageTier(r, board.roster(t.id()).stream().map(m -> BoardRules.tierName(m.get(2))).toList());
		return r.tiers().get(Math.max(idx, 0));
	}

	/** 승강전 조건: ours 가 리그 1위, author 가 바로 위 리그 최하위, 두 리그 모두 배치 끝난 팀 10팀 이상 */
	boolean promo(TeamRow ours, TeamRow author, Map<UUID, int[]> ranks) {
		if (ours.league() == null || author.league() == null || ours.clanId().equals(author.clanId())
				|| !ours.game().equals(author.game()) || !ours.server().equals(author.server())
				|| !author.league().equals(BoardRules.leagueAbove(ours.game(), ours.league()))) {
			return false;
		}
		int[] r1 = ranks.computeIfAbsent(ours.id(), id -> board.rank(ours));
		int[] r2 = ranks.computeIfAbsent(author.id(), id -> board.rank(author));
		return r1[0] == 1 && r1[1] >= PROMO_MIN_TEAMS && r2[0] == r2[1] && r2[1] >= PROMO_MIN_TEAMS;
	}

	/** 프로필의 포지션별 티어 — 주 포지션은 current_tier + 단계, 나머지는 sub_tiers */
	Map<String, String> profileTiers(ProfileRow p) {
		var out = new LinkedHashMap<String, String>();
		if (p == null) {
			return out;
		}
		if (p.position() != null && !p.position().isBlank() && p.tier() != null && !p.tier().isBlank()) {
			out.put(p.position().strip(), withDivision(p.tier(), p.division()));
		}
		if (p.subTiers() != null) {
			for (SubTier s : json.readValue(p.subTiers(), SubTier[].class)) {
				if (s.position() != null && !s.position().isBlank() && s.tier() != null && !s.tier().isBlank()) {
					out.putIfAbsent(s.position().strip(), withDivision(s.tier(), s.division()));
				}
			}
		}
		return out;
	}

	private record SubTier(String position, String tier, String division) {
	}

	private static String withDivision(String tier, String division) {
		return division == null || division.isBlank() ? tier.strip() : tier.strip() + " " + division.strip();
	}

	/** 게시판 서버는 KR · ASIA · NA */
	static String boardServer(String value) {
		return Region.parse(value)
			.filter(r -> r != Region.EU)
			.map(Region::name)
			.orElseThrow(() -> invalid("서버(server)는 KR · ASIA · NA 중 하나입니다"));
	}

	static void requirePlayer(AuthSession viewer) {
		if (viewer == null) {
			throw ApiException.unauthorized();
		}
		if (viewer.role() != User.Role.PLAYER) {
			throw new ApiException(HttpStatus.FORBIDDEN, "NOT_PLAYER", "선수 계정만 쓸 수 있습니다");
		}
	}

	static String limit(String v, String label) {
		String s = v == null ? "" : v.strip();
		if (s.isEmpty() || s.length() > FIELD_MAX) {
			throw invalid(label + "은(는) 1~" + FIELD_MAX + "자입니다");
		}
		return s;
	}

	static ApiException notStaff() {
		return new ApiException(HttpStatus.FORBIDDEN, "NOT_CLAN_STAFF", "그 게임 팀의 클랜장 · 운영진 · 팀장만 할 수 있습니다");
	}

}
