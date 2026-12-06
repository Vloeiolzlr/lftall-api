package com.lftall.common;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 게임 · 포지션 · 티어 · 경기 방식 같은 한국어 "값"의 영어 이름 (L-4 #161). 알림 · DM · 메일 문구에만 씀 — DB · 응답 값은 그대로 한국어.
 * lftall-web src/i18n/labels.ts 와 같은 이름. 값을 새로 늘리면 두 곳 다 한 줄씩. 모르는 값은 한국어 그대로
 */
public final class Labels {

	private static final Map<String, String> EN = Map.ofEntries(
			// 게임
			Map.entry("오버워치 2", "Overwatch 2"), Map.entry("발로란트", "VALORANT"),
			Map.entry("리그 오브 레전드", "League of Legends"), Map.entry("배틀그라운드", "PUBG: BATTLEGROUNDS"),
			// 포지션
			Map.entry("탱커", "Tank"), Map.entry("딜러", "DPS"), Map.entry("힐러", "Support"),
			Map.entry("타격대", "Duelist"), Map.entry("척후대", "Initiator"), Map.entry("감시자", "Sentinel"),
			Map.entry("전략가", "Controller"), Map.entry("탑", "Top"), Map.entry("정글", "Jungle"),
			Map.entry("미드", "Mid"), Map.entry("원딜", "ADC"), Map.entry("서포터", "Support"),
			// 티어
			Map.entry("아이언", "Iron"), Map.entry("브론즈", "Bronze"), Map.entry("실버", "Silver"),
			Map.entry("골드", "Gold"), Map.entry("플래티넘", "Platinum"), Map.entry("에메랄드", "Emerald"),
			Map.entry("다이아몬드", "Diamond"), Map.entry("마스터", "Master"), Map.entry("그랜드마스터", "Grandmaster"),
			Map.entry("챔피언", "Champion"), Map.entry("초월자", "Ascendant"), Map.entry("불멸", "Immortal"),
			Map.entry("레디언트", "Radiant"), Map.entry("챌린저", "Challenger"), Map.entry("배치 중", "Placement"),
			// 스태프 직군
			Map.entry("감독", "Head Coach"), Map.entry("코치", "Coach"), Map.entry("분석가", "Analyst"),
			Map.entry("매니저", "Manager"), Map.entry("스트리밍 · 미디어", "Streaming · Media"),
			// 클랜대전 방식 (WarRules)
			Map.entry("1세트", "1 game"), Map.entry("2세트 선승", "First to 2"), Map.entry("3세트 선승", "First to 3"),
			Map.entry("맵 1개", "1 map"), Map.entry("맵 3개", "3 maps"), Map.entry("단판", "Bo1"),
			// 클랜대전 취소 사유 (고르는 값)
			Map.entry("인원 부족", "Not enough players"), Map.entry("일정 겹침", "Schedule conflict"),
			Map.entry("서버 · 기술 문제", "Server · technical issue"),
			// 지역
			Map.entry("한국", "Korea"), Map.entry("아시아", "Asia"), Map.entry("북미", "North America"),
			Map.entry("유럽", "Europe"),
			// 공지 종류
			Map.entry("점검", "Maintenance"), Map.entry("업데이트", "Update"), Map.entry("정책 변경", "Policy"),
			Map.entry("이벤트", "Event"), Map.entry("공지", "Notice"),
			// 신고 대상 종류 (ReportRules.Kind)
			Map.entry("공고", "Posting"), Map.entry("프로필", "Profile"), Map.entry("구단", "Team"),
			Map.entry("모집", "Recruit post"));

	private static final Pattern STEP = Pattern.compile("^(.+) (\\d)$");
	private static final Pattern BO = Pattern.compile("^(\\d+)판 \\d+선승$");
	private static final Pattern LEAGUE = Pattern.compile("^(.+) 리그$");

	private Labels() {
	}

	/** 값 → 그 언어 이름. 한국어면 그대로 */
	public static String of(String value, Lang lang) {
		return lang == Lang.EN ? en(value) : value;
	}

	/** 값 → 영어 이름. "그랜드마스터 4" · "5판 3선승" · "마스터 리그", "탱커 · 딜러" 처럼 묶인 값도 바꿈 */
	public static String en(String value) {
		if (value == null || value.isBlank()) {
			return value;
		}
		String exact = EN.get(value);
		if (exact != null) {
			return exact;
		}
		Matcher m = STEP.matcher(value);
		if (m.matches() && EN.containsKey(m.group(1))) {
			return EN.get(m.group(1)) + " " + m.group(2);
		}
		m = BO.matcher(value);
		if (m.matches()) {
			return "Bo" + m.group(1);
		}
		m = LEAGUE.matcher(value);
		if (m.matches()) {
			return en(m.group(1)) + " League";
		}
		if (value.contains(" · ")) {
			var out = new StringBuilder();
			for (String part : value.split(" · ")) {
				out.append(out.isEmpty() ? "" : " · ").append(en(part));
			}
			return out.toString();
		}
		return value;
	}

}
