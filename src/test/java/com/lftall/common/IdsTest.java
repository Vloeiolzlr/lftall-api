package com.lftall.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.lftall.common.error.ApiException;

/** id 글자 → UUID (#209) — 스프링 · DB 없이 도는 단위 테스트 */
class IdsTest {

	@Test
	void UUID_모양이면_그대로_바꾼다() {
		UUID id = UUID.randomUUID();
		assertThat(Ids.uuid(id.toString())).isEqualTo(id);
	}

	@Test
	void 모양이_틀리거나_비면_404() {
		for (String bad : new String[] { "me", "", "123", null }) {
			assertThatThrownBy(() -> Ids.uuid(bad)).isInstanceOfSatisfying(ApiException.class,
					e -> assertThat(e.code()).isEqualTo("NOT_FOUND"));
		}
	}

	@Test
	void invalid_는_400_VALIDATION_FAILED() {
		ApiException e = ApiException.invalid("닉네임을 입력해 주세요");
		assertThat(e.status().value()).isEqualTo(400);
		assertThat(e.code()).isEqualTo("VALIDATION_FAILED");
		assertThat(e.getMessage()).isEqualTo("닉네임을 입력해 주세요");
	}

}
