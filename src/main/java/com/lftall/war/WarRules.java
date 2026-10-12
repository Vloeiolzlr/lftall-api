package com.lftall.war;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.lftall.common.Codes.Game;

/**
 * 게임별 클랜대전 규칙 (프론트 src/lib/clan-war.ts · clan-list.ts · postings.ts 와 같은 값) + 스코어 · Elo 계산.
 * DB 를 안 쓰는 순수 계산만 모아 둠
 */
public final class WarRules {

	private WarRules() {
	}

	/** 오버워치는 5 · 5, 발로란트는 5명 아무나 — 역할 고정이 없는 게임의 need 키 */
	public static final String ANY = "_ANY";

	public static final int STARTERS = 5;

	public static final int SUBS_MAX = 2;

	public static final int PLACEMENT_GAMES = 5;

	public static final int K = 32;

	/** 승강전 K (1.5배) */
	public static final int K_PROMO = 48;

	/** 일정 변경 · 역제안 날짜는 한국 날짜 기준 (2026-10-12 결정, #27) */
	public static final ZoneId KST = ZoneId.of("Asia/Seoul");

	/** 일정 변경 · 역제안: 내일 ~ 14일 뒤 */
	public static final int RESCHEDULE_DAYS_MAX = 14;

	/**
	 * 게임 하나의 규칙. leagues 는 [이름, 최소 레이팅] — 프론트가 쓰는 표시용 상수 (실제 리그는 배정값).
	 * tiers 는 낮은 → 높은 순서, 리그 이름 = 티어 이름
	 */
	public record Rules(List<List<Object>> leagues, List<String> tiers, Map<String, Integer> need,
			List<List<String>> formats, String unit, String needNote) {

		public boolean allowsFormat(String format) {
			return formats.stream().anyMatch(f -> f.get(0).equals(format));
		}

		public int tierIndex(String tier) {
			return tier == null ? -1 : tiers.indexOf(tier.trim());
		}
	}

	private static final Map<String, List<String>> SCORE_OPTIONS = Map.of(
			"단판", List.of("1 : 0", "0 : 1"),
			"3판 2선승", List.of("2 : 0", "2 : 1", "1 : 2", "0 : 2"),
			"5판 3선승", List.of("3 : 0", "3 : 1", "3 : 2", "2 : 3", "1 : 3", "0 : 3"));

	private static final Rules OW2 = new Rules(
			leagues(new String[] { "골드", "플래티넘", "에메랄드", "다이아몬드", "마스터", "그랜드마스터", "챔피언" },
					new int[] { 0, 600, 800, 1000, 1200, 1400, 1600 }),
			List.of("골드", "플래티넘", "에메랄드", "다이아몬드", "마스터", "그랜드마스터", "챔피언"),
			need("탱커", 1, "딜러", 2, "힐러", 2),
			List.of(List.of("3판 2선승", "2세트 선승"), List.of("5판 3선승", "3세트 선승")), "세트",
			"탱커 1 · 딜러 2 · 힐러 2, 교체 선수는 2명까지예요.");

	private static final Rules VAL = new Rules(
			leagues(new String[] { "골드", "플래티넘", "다이아몬드", "초월자", "불멸", "레디언트" },
					new int[] { 0, 800, 1000, 1200, 1400, 1600 }),
			List.of("골드", "플래티넘", "다이아몬드", "초월자", "불멸", "레디언트"),
			need(ANY, 5),
			List.of(List.of("단판", "맵 1개"), List.of("3판 2선승", "맵 3개")), "맵",
			"역할 상관없이 5명, 교체 선수는 2명까지예요. 역할(타격대·척후대·감시자·전략가)은 참고로만 보여요.");

	private static final Rules LOL = new Rules(
			leagues(new String[] { "골드", "플래티넘", "에메랄드", "다이아몬드", "마스터", "그랜드마스터", "챌린저" },
					new int[] { 0, 600, 800, 1000, 1200, 1400, 1600 }),
			List.of("골드", "플래티넘", "에메랄드", "다이아몬드", "마스터", "그랜드마스터", "챌린저"),
			need("탑", 1, "정글", 1, "미드", 1, "원딜", 1, "서포터", 1),
			List.of(List.of("단판", "1세트"), List.of("3판 2선승", "2세트 선승"), List.of("5판 3선승", "3세트 선승")), "세트",
			"탑 · 정글 · 미드 · 원딜 · 서포터 1명씩, 교체 선수는 2명까지예요.");

	/** game 은 코드 (OW2 · VAL · LOL) */
	public static Rules of(String game) {
		return switch (Game.valueOf(game)) {
			case OW2 -> OW2;
			case VAL -> VAL;
			case LOL -> LOL;
		};
	}

	// ─────────── 스코어 ───────────

	/** "3:2" · " 3 : 2 " → "3 : 2". 이 방식에서 고를 수 있는 값이 아니면 null */
	public static String normalizeScore(String format, String score) {
		if (score == null) {
			return null;
		}
		String[] parts = score.split(":");
		if (parts.length != 2) {
			return null;
		}
		String s = parts[0].trim() + " : " + parts[1].trim();
		return SCORE_OPTIONS.getOrDefault(format, List.of()).contains(s) ? s : null;
	}

	/** "3 : 2" → "2 : 3" (상대 기준으로 뒤집기) */
	public static String flip(String score) {
		String[] p = score.split(" : ");
		return p[1] + " : " + p[0];
	}

	/** 앞 숫자가 크면 이김 (무승부 스코어는 없음) */
	public static boolean wins(String score) {
		String[] p = score.split(" : ");
		return Integer.parseInt(p[0]) > Integer.parseInt(p[1]);
	}

	/** 노쇼 몰수승 스코어 (이긴 팀 기준, 프론트 forfeitScore 와 같은 값) — 단판 1:0 · 3판 2:0 · 5판 3:0 */
	public static String forfeitScore(String format) {
		return switch (format) {
			case "단판" -> "1 : 0";
			case "3판 2선승" -> "2 : 0";
			default -> "3 : 0";
		};
	}

	// ─────────── 일정 ───────────

	/** 바꾸려는 시각이 한국 날짜로 내일 0시 ~ 14일 뒤 23:59 안인지 */
	public static boolean inRescheduleRange(Instant at, Instant now) {
		if (at == null) {
			return false;
		}
		LocalDate today = now.atZone(KST).toLocalDate();
		LocalDate day = at.atZone(KST).toLocalDate();
		return day.isAfter(today) && !day.isAfter(today.plusDays(RESCHEDULE_DAYS_MAX));
	}

	// ─────────── Elo ───────────

	/** 확정 결과로 바뀌는 레이팅 (프론트 ratingDeltas 와 같은 반올림) */
	public static int delta(int mine, int opp, boolean won, boolean promo) {
		double e = 1 / (1 + Math.pow(10, (opp - mine) / 400.0));
		int k = promo ? K_PROMO : K;
		return won ? (int) Math.round(k * (1 - e)) : -(int) Math.round(k * e);
	}

	// ─────────── 평균 티어 ───────────

	/** 티어 번호 평균(반올림). 모르는 · 빈 티어는 뺌, 하나도 없으면 -1 */
	public static int averageTier(Rules r, List<String> tiers) {
		var idx = new ArrayList<Integer>();
		for (String t : tiers) {
			int i = r.tierIndex(t);
			if (i >= 0) {
				idx.add(i);
			}
		}
		if (idx.isEmpty()) {
			return -1;
		}
		return (int) Math.round(idx.stream().mapToInt(Integer::intValue).average().orElse(0));
	}

	// ─────────── 안쪽 ───────────

	private static List<List<Object>> leagues(String[] names, int[] mins) {
		var out = new ArrayList<List<Object>>();
		for (int i = 0; i < names.length; i++) {
			out.add(List.of(names[i], mins[i]));
		}
		return List.copyOf(out);
	}

	private static Map<String, Integer> need(Object... kv) {
		var out = new LinkedHashMap<String, Integer>();
		for (int i = 0; i < kv.length; i += 2) {
			out.put((String) kv[i], (Integer) kv[i + 1]);
		}
		return java.util.Collections.unmodifiableMap(out);
	}

}
