package com.lftall.common;

/**
 * 회원 언어 (#161) — users.locale 값. 서버가 만드는 알림 · DM · 메일 문구를 고를 때 씀.
 * 웹 주소: 한국어는 그대로, 영어는 /en 을 붙임 (lftall-web src/i18n/config.ts localePath 와 같은 규칙)
 */
public enum Lang {
	KO, EN;

	/** 요청 · DB 값 → 언어. 비었거나 모르는 값은 한국어 */
	public static Lang of(String value) {
		return "en".equalsIgnoreCase(value) ? EN : KO;
	}

	/** DB · 응답에 쓰는 값 (ko · en) */
	public String code() {
		return this == EN ? "en" : "ko";
	}

	/** 한국어 · 영어 중 하나 고르기 */
	public String pick(String ko, String en) {
		return this == EN ? en : ko;
	}

	/** 웹 경로 앞에 언어 붙이기 — "/clans/war" → 영어면 "/en/clans/war". 관리자 화면은 한국어만 */
	public String path(String href) {
		if (this == KO || href == null || !href.startsWith("/") || href.startsWith("/admin")) {
			return href;
		}
		return "/".equals(href) ? "/en" : "/en" + href;
	}

	/** 요청 body 검증용 정규식 */
	public static final String PATTERN = "ko|en";
}
