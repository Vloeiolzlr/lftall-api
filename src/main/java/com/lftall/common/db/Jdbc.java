package com.lftall.common.db;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

/** JdbcTemplate 로 읽고 쓸 때 쓰는 작은 도우미 — Repository 마다 있던 복사본을 모음 (#213) */
public final class Jdbc {

	private Jdbc() {
	}

	/** timestamptz 칸 → Instant (NULL 이면 null) */
	public static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
		return t == null ? null : t.toInstant();
	}

	/** Instant → SQL 에 넣을 값 (UTC, null 이면 NULL) */
	public static OffsetDateTime ts(Instant at) {
		return at == null ? null : at.atOffset(ZoneOffset.UTC);
	}

	/** text[] 칸 → 글자 목록 (NULL 이면 빈 목록) */
	public static List<String> strings(ResultSet rs, String column) throws SQLException {
		Array a = rs.getArray(column);
		return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
	}

}
