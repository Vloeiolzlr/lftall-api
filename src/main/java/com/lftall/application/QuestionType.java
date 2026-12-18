package com.lftall.application;

/** 지원서 질문 종류 (#227). 저장 · 응답은 이름 그대로 (SHORT · LONG · …) */
enum QuestionType {
	SHORT, LONG, CHOICE, MULTI, DATE, FILE;

	/** 선택지가 있는 질문 (하나 고르기 · 여러 개 고르기) */
	boolean hasOptions() {
		return this == CHOICE || this == MULTI;
	}
}
