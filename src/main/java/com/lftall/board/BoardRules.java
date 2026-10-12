package com.lftall.board;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import com.lftall.common.Codes.Game;
import com.lftall.war.WarRules;
import com.lftall.war.WarRules.Rules;

/**
 * 대전 게시판 규칙 (2026-10-12 결정, #29) — DB 를 안 쓰는 순수 계산만.
 * 포지션은 프론트 clan-board.ts (OW_BOARD · VAL_BOARD) 와 같은 값, 리그 · 티어 · 방식은 WarRules 것을 씀
 */
public final class BoardRules {

	private BoardRules() {
	}

	public static final List<String> KINDS = List.of("MATCH", "MERC_WANTED", "MERC_OFFER");

	/** 오늘부터 14일 뒤 경기까지 */
	public static final int MAX_DAYS = 14;

	/** 팀마다 열린 글 (상대 구함 + 용병 구함) */
	public static final int TEAM_OPEN_MAX = 3;

	/** 선수마다 열린 용병 지원 글 */
	public static final int OFFER_OPEN_MAX = 1;

	public static final int MATCH_ROSTER_MIN = 5;

	public static final int ROSTER_MAX = 12;

	public static final int NEEDS_MAX = 5;

	public static final int TITLE_MAX = 60;

	public static final int BODY_MAX = 1000;

	public static final int MESSAGE_MAX = 500;

	/** 게임별 포지션 — 발로란트 역할은 참고용 */
	public static List<String> positions(String game) {
		return switch (Game.valueOf(game)) {
			case OW2 -> List.of("탱커", "딜러", "힐러");
			case VAL -> List.of("타격대", "척후대", "감시자", "전략가");
			case LOL -> List.of("탑", "정글", "미드", "원딜", "서포터");
		};
	}

	/** 경기 시각이 지금 이후이고, 작성자 시간대로 오늘부터 14일 뒤 23:59 까지인지 */
	public static boolean inRange(Instant at, Instant now, ZoneId zone) {
		if (at == null || !at.isAfter(now)) {
			return false;
		}
		LocalDate last = now.atZone(zone).toLocalDate().plusDays(MAX_DAYS);
		return !at.atZone(zone).toLocalDate().isAfter(last);
	}

	/** "마스터 3" → "마스터" (단계 뗀 티어 이름) */
	public static String tierName(String tier) {
		if (tier == null) {
			return null;
		}
		String t = tier.strip();
		int sp = t.lastIndexOf(' ');
		return sp > 0 && t.substring(sp + 1).chars().allMatch(Character::isDigit) ? t.substring(0, sp) : t;
	}

	/** 용병 티어 → 게시판 리그. 리그에 없는 낮은 티어(실버 등)는 가장 아래 리그 */
	public static String leagueOfTier(String game, String tier) {
		Rules r = WarRules.of(game);
		int i = r.tierIndex(tierName(tier));
		return r.tiers().get(Math.max(i, 0));
	}

	/** 바로 위 리그 (최상위면 null) */
	public static String leagueAbove(String game, String league) {
		List<String> tiers = WarRules.of(game).tiers();
		int i = tiers.indexOf(league);
		return i < 0 || i + 1 >= tiers.size() ? null : tiers.get(i + 1);
	}

	/**
	 * 티어 비교용 점수 — 티어 순서가 높을수록, 같은 티어면 단계 숫자가 작을수록 큼. 모르는 티어는 -1
	 * (프론트 tierScore 와 같은 순서)
	 */
	public static int score(String game, String tier) {
		int i = WarRules.of(game).tierIndex(tierName(tier));
		if (i < 0) {
			return -1;
		}
		String name = tierName(tier);
		String rest = tier.strip().substring(name.length()).strip();
		int step = rest.isEmpty() ? 0 : Math.min(Integer.parseInt(rest), 9);
		return i * 10 + (rest.isEmpty() ? 9 : 9 - step);
	}

}
