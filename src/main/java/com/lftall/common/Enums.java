package com.lftall.common;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 글자 → enum (#211) */
public final class Enums {

	private Enums() {
	}

	/** 이름이 같은 값. null 이거나 없는 이름이면 null (주소의 필터 값 검사용) */
	public static <E extends Enum<E>> E of(Class<E> type, String name) {
		if (name == null) {
			return null;
		}
		for (E e : type.getEnumConstants()) {
			if (e.name().equals(name)) {
				return e;
			}
		}
		return null;
	}

	/** 모든 이름 (허용 값 목록용) */
	public static <E extends Enum<E>> Set<String> names(Class<E> type) {
		return Stream.of(type.getEnumConstants()).map(Enum::name).collect(Collectors.toUnmodifiableSet());
	}

}
