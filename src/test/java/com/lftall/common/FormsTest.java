package com.lftall.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.lftall.common.Codes.Game;
import com.lftall.common.Codes.Level;
import com.lftall.common.error.ApiException;

/** 입력 칸 도우미 · 레벨 · 게임 로고 (#223) */
class FormsTest {

	@Test
	void 공백을_자르고_빈_값은_null() {
		assertThat(Forms.strip("  팀 ")).isEqualTo("팀");
		assertThat(Forms.strip("   ")).isNull();
		assertThat(Forms.strip(null)).isNull();
	}

	@Test
	void 길이를_넘으면_400() {
		assertThat(Forms.max(" abc ", 3, "이름")).isEqualTo("abc");
		assertThat(Forms.max(" ", 3, "이름")).isNull();
		assertThatThrownBy(() -> Forms.max("abcd", 3, "이름")).isInstanceOf(ApiException.class)
				.hasMessage("이름 는 3자까지입니다");
	}

	@Test
	void 필수_칸이_비면_400() {
		assertThat(Forms.need(" 팀 ", 10, "이름")).isEqualTo("팀");
		assertThatThrownBy(() -> Forms.need(" ", 10, "이름")).hasMessage("이름 을 입력해 주세요");
		assertThatThrownBy(() -> Forms.need("abcd", 3, "이름")).hasMessage("이름 는 3자까지입니다");
	}

	@Test
	void 고르는_칸은_all_이면_400() {
		assertThat(Forms.choice(" KR ", "지역")).isEqualTo("KR");
		assertThatThrownBy(() -> Forms.choice("all", "지역")).hasMessage("지역 을 선택하세요");
		assertThatThrownBy(() -> Forms.choice(null, "지역")).hasMessage("지역 을 선택하세요");
	}

	@Test
	void 레벨은_코드만_받고_표시는_프로_아니면_아마추어() {
		assertThat(Level.valid("PRO")).isTrue();
		assertThat(Level.valid("AMATEUR")).isTrue();
		assertThat(Level.valid("프로")).isFalse();
		assertThat(Level.valid(null)).isFalse();
		assertThat(Level.labelOf("PRO")).isEqualTo("프로");
		assertThat(Level.labelOf("AMATEUR")).isEqualTo("아마추어");
	}

	@Test
	void 게임_로고는_프론트_파일_경로() {
		assertThat(Game.OW2.logo()).isEqualTo("/games/ow2.png");
		assertThat(Game.VAL.logo()).isEqualTo("/games/valorant.svg");
		assertThat(Game.LOL.logo()).isEqualTo("/games/lol.png");
	}

}
