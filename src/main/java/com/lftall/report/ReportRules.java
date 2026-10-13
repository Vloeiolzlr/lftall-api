package com.lftall.report;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 신고 규칙 (2026-10-13 결정, #41) — 종류 · 사유 목록 · 긴급 · 자동 감지
 * - 종류: 요청 · 응답은 한글(공고 · 프로필 · 구단 · 모집), DB 는 코드(POSTING · PROFILE · ORG · RECRUIT)
 * - 사유: 프론트 REPORT_REASONS_BY_KIND 와 같은 목록만. 기타면 내용 5자 이상
 * - 긴급: 신고자 3명 이상 또는 자동 감지에 "입금 요구"
 * - 자동 감지: 외부 링크 N · 입금 요구 · 전화번호 포함 (유명 이름 · 비하 표현은 단어 목록이 필요해서 나중에)
 */
public final class ReportRules {

	private ReportRules() {
	}

	public enum Kind {
		POSTING("공고", "/postings/"), PROFILE("프로필", "/players/"), ORG("구단", "/orgs/"),
		RECRUIT("모집", "/clans/recruit/");

		private final String label;
		private final String href;

		Kind(String label, String href) {
			this.label = label;
			this.href = href;
		}

		public String label() {
			return label;
		}

		/** 대상 페이지 (ReportCase.targetHref) */
		public String href(String targetId) {
			return href + targetId;
		}

		/** "공고" 또는 "POSTING" */
		public static Optional<Kind> parse(String value) {
			if (value == null) {
				return Optional.empty();
			}
			String v = value.trim();
			return Arrays.stream(values()).filter(k -> k.name().equals(v) || k.label.equals(v)).findFirst();
		}
	}

	public static final String OTHER = "기타";

	/** 프론트 src/lib/admin-reports.ts REPORT_REASONS_BY_KIND 와 같게 */
	static final Map<Kind, List<String>> REASONS = Map.of(
			Kind.POSTING, List.of("연락처 외부 유도", "허위 정보", "사칭 의심", "욕설·비하", "스팸·광고", OTHER),
			Kind.PROFILE, List.of("사칭 의심", "허위 경력", "연락처 외부 유도", "욕설·비하", "스팸·광고", OTHER),
			Kind.ORG, List.of("구단 사칭", "허위 구단 정보", "실체 없는 구단", "연락처 외부 유도", "욕설·비하", OTHER),
			Kind.RECRUIT, List.of("허위 모집", "클랜 사칭", "연락처 외부 유도", "부적절한 이미지", "욕설·비하", OTHER));

	public static boolean validReason(Kind kind, String reason) {
		return REASONS.get(kind).contains(reason);
	}

	/** 기타를 고르면 내용 5자 이상 (프론트 ReportButton 과 같음) */
	public static final int OTHER_MIN_TEXT = 5;

	public static final int URGENT_REPORTERS = 3;

	public static final String FLAG_PAYMENT = "입금 요구";

	public static boolean urgent(int reporters, List<String> flagged) {
		return reporters >= URGENT_REPORTERS || flagged.contains(FLAG_PAYMENT);
	}

	private static final Pattern LINK = Pattern.compile(
			"(?i)(https?://\\S+|open\\.kakao\\.com\\S*|discord\\.gg/\\S+|discord\\.com/invite/\\S+|t\\.me/\\S+)");
	private static final Pattern PAYMENT = Pattern.compile("입금|선입금|참가비|회비");
	private static final Pattern PHONE = Pattern.compile("01[016789][-\\s.]?\\d{3,4}[-\\s.]?\\d{4}");

	/** 신고 시점 사본(제목 + 본문)에서 자동 감지 */
	public static List<String> flags(String text) {
		var out = new ArrayList<String>();
		if (text == null || text.isBlank()) {
			return out;
		}
		int links = 0;
		Matcher m = LINK.matcher(text);
		while (m.find()) {
			links++;
		}
		if (links > 0) {
			out.add("외부 링크 " + links);
		}
		if (PAYMENT.matcher(text).find()) {
			out.add(FLAG_PAYMENT);
		}
		if (PHONE.matcher(text).find()) {
			out.add("전화번호 포함");
		}
		return out;
	}

}
