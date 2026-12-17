package com.lftall.common;

import java.util.UUID;

import com.lftall.common.error.ApiException;

/** 주소 · 요청의 id 글자 다루기 (#209) */
public final class Ids {

	private Ids() {
	}

	/**
	 * id 글자 → UUID. 비었거나 UUID 모양이 아니면 404 — 없는 것과 똑같이 답해서 id 모양으로 무엇이 있는지 알 수 없게 함
	 */
	public static UUID uuid(String id) {
		if (id == null) {
			throw ApiException.notFound();
		}
		try {
			return UUID.fromString(id);
		}
		catch (IllegalArgumentException e) {
			throw ApiException.notFound();
		}
	}

}
