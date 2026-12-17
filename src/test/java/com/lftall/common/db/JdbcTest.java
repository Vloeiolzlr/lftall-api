package com.lftall.common.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Array;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.lftall.common.Texts;

/** DB 읽기 · 글자 도우미 (#213) — ResultSet 은 가짜(mock)라 DB 없이 돎 */
class JdbcTest {

	private static final Instant AT = Instant.parse("2026-12-17T04:30:00Z");

	@Test
	void instant_는_시각을_Instant_로_NULL_이면_null() throws Exception {
		ResultSet rs = mock(ResultSet.class);
		when(rs.getObject("at", OffsetDateTime.class)).thenReturn(AT.atOffset(ZoneOffset.ofHours(9)));
		when(rs.getObject("none", OffsetDateTime.class)).thenReturn(null);

		assertThat(Jdbc.instant(rs, "at")).isEqualTo(AT);
		assertThat(Jdbc.instant(rs, "none")).isNull();
	}

	@Test
	void ts_는_UTC_시각_null_이면_null() {
		assertThat(Jdbc.ts(AT)).isEqualTo(OffsetDateTime.of(2026, 12, 17, 4, 30, 0, 0, ZoneOffset.UTC));
		assertThat(Jdbc.ts(null)).isNull();
	}

	@Test
	void strings_는_배열을_목록으로_NULL_이면_빈_목록() throws Exception {
		ResultSet rs = mock(ResultSet.class);
		Array a = mock(Array.class);
		when(a.getArray()).thenReturn(new String[] { "OW2", "VAL" });
		when(rs.getArray("games")).thenReturn(a);
		when(rs.getArray("none")).thenReturn(null);

		assertThat(Jdbc.strings(rs, "games")).containsExactly("OW2", "VAL");
		assertThat(Jdbc.strings(rs, "none")).isEmpty();
	}

	@Test
	void blank_는_null_빈칸_공백만() {
		assertThat(Texts.blank(null)).isTrue();
		assertThat(Texts.blank("")).isTrue();
		assertThat(Texts.blank("  ")).isTrue();
		assertThat(Texts.blank(" a ")).isFalse();
	}

}
