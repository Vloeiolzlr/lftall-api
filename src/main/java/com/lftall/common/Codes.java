package com.lftall.common;

import java.util.Arrays;
import java.util.Optional;

/**
 * 고정 값: DB 에는 코드(OW2 · KR), 응답에는 화면 표시값("오버워치 2" · "한국") — BACKEND.md 2장.
 * 요청은 둘 다 받습니다.
 */
public final class Codes {

	private Codes() {
	}

	public enum Game {
		OW2("오버워치 2", "/games/ow2.png"), VAL("발로란트", "/games/valorant.svg"), LOL("리그 오브 레전드", "/games/lol.png");

		private final String label;
		private final String logo;

		Game(String label, String logo) {
			this.label = label;
			this.logo = logo;
		}

		public String label() {
			return label;
		}

		/** 게임 로고 — 프론트 public/games 의 파일 (#223) */
		public String logo() {
			return logo;
		}

		public static Optional<Game> parse(String value) {
			return find(values(), value, Game::label);
		}
	}

	public enum Region {
		KR("한국"), ASIA("아시아"), NA("북미"), EU("유럽");

		private final String label;

		Region(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}

		public static Optional<Region> parse(String value) {
			return find(values(), value, Region::label);
		}
	}

	/** 선수 · 공고 레벨 (#223). 요청은 코드만 받음 (PRO · AMATEUR) */
	public enum Level {
		PRO("프로"), AMATEUR("아마추어");

		private final String label;

		Level(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}

		/** PRO · AMATEUR 중 하나인지 */
		public static boolean valid(String code) {
			return Enums.of(Level.class, code) != null;
		}

		/** "PRO" → 프로, 그 밖 → 아마추어 */
		public static String labelOf(String code) {
			return (PRO.name().equals(code) ? PRO : AMATEUR).label;
		}
	}

	/** 코드("OW2") 또는 표시값("오버워치 2")으로 찾기 */
	private static <E extends Enum<E>> Optional<E> find(E[] values, String value,
			java.util.function.Function<E, String> label) {
		if (value == null) {
			return Optional.empty();
		}
		String v = value.trim();
		return Arrays.stream(values).filter(e -> e.name().equals(v) || label.apply(e).equals(v)).findFirst();
	}

}
