package com.lftall.common;

import static com.lftall.common.error.ApiException.invalid;

/** 입력 칸 검사 도우미: 공백 자르기 · 필수 · 길이 · 선택 (#223) */
public final class Forms {

	private Forms() {
	}

	/** 앞뒤 공백 자르고 빈 값은 null */
	public static String strip(String v) {
		if (v == null) {
			return null;
		}
		String t = v.strip();
		return t.isEmpty() ? null : t;
	}

	/** 앞뒤 공백 자르고 길이 확인. 비면 null, 길이 넘으면 400 */
	public static String max(String v, int maxLength, String name) {
		String t = strip(v);
		if (t != null && t.length() > maxLength) {
			throw invalid(name + " 는 " + maxLength + "자까지입니다");
		}
		return t;
	}

	/** 꼭 채워야 하는 칸: 비었으면 400, 길이 넘으면 400 */
	public static String need(String v, int maxLength, String name) {
		String t = max(v, maxLength, name);
		if (t == null) {
			throw invalid(name + " 을 입력해 주세요");
		}
		return t;
	}

	/** 고르는 칸: 비었거나 "all"(미선택) 이면 400 */
	public static String choice(String v, String name) {
		String t = strip(v);
		if (t == null || "all".equals(t)) {
			throw invalid(name + " 을 선택하세요");
		}
		return t;
	}

}
