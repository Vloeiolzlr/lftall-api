package com.lftall.translate;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * 응답 + AI 번역본 (#199). value 의 칸은 그대로 펼쳐서 내보내고, 번역본이 있으면 translation 칸 하나만 더함.
 * ?lang=en 이 아니거나 번역본이 없으면 translation 칸 자체가 없음 → 지금 응답과 똑같음.
 */
public record Translated<T>(@JsonUnwrapped T value, @JsonInclude(JsonInclude.Include.NON_NULL) Translation translation) {

	/**
	 * 번역본. fields = 칸 이름 → 번역문 (ContentSources 의 이름: title · sections.0.body · bio …).
	 * 원문에서 번역본이 없는 칸은 빠짐 → 화면은 그 칸만 원문을 씀. machine = 사람 검수 없는 기계 번역
	 */
	public record Translation(String lang, boolean machine, Map<String, String> fields) {
	}

	/** lang 이 영어일 때만 번역본을 붙임 */
	public static boolean wantsEn(String lang) {
		return lang != null && lang.strip().toLowerCase().startsWith(TranslationService.EN);
	}

}
