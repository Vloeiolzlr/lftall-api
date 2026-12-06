package com.lftall.common;

import java.util.Locale;
import org.springframework.http.HttpStatus;
import com.lftall.common.error.ApiException;

/**
 * 공개 목록 정렬 (?sort=latest|popular). 안 보내면 DEFAULT = 목록마다 정해 둔 기본 순서.
 * POPULAR = 누적 조회수 많은 순, 같으면 최신순.
 */
public enum ListSort {
	DEFAULT, LATEST, POPULAR;

	public static ListSort parse(String value) {
		if (value == null || value.isBlank()) {
			return DEFAULT;
		}
		return switch (value.strip().toLowerCase(Locale.ROOT)) {
			case "latest" -> LATEST;
			case "popular" -> POPULAR;
			default -> throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
					"sort 는 latest · popular 중 하나입니다");
		};
	}
}
