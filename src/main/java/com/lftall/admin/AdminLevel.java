package com.lftall.admin;

/** 관리자 등급 (admin_accounts.level) — 최고관리자 · 운영자. 이름이 DB · API 값 그대로 (#215) */
public enum AdminLevel {

	SUPER, OPERATOR;

	/** 화면 · 메일에 쓰는 이름 */
	public String label() {
		return this == SUPER ? "최고관리자" : "운영자";
	}

}
