package com.lftall.common;

/** 글자 도우미 (#213) */
public final class Texts {

	private Texts() {
	}

	/** null 이거나 공백뿐인지 */
	public static boolean blank(String v) {
		return v == null || v.isBlank();
	}

}
