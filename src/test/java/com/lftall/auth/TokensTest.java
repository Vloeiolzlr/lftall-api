package com.lftall.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 비밀 토큰 (#227) — 세션 · 비밀번호 재설정 · 관리자 초대 등이 같이 씀 */
class TokensTest {

	@Test
	void 토큰은_43자_URL_안전_글자이고_매번_다름() {
		String a = Tokens.newToken();
		assertThat(a).hasSize(43).matches("[A-Za-z0-9_-]+");
		assertThat(Tokens.newToken()).isNotEqualTo(a);
	}

	@Test
	void 해시는_SHA256_32바이트이고_같은_토큰이면_같음() {
		assertThat(Tokens.hash("abc")).hasSize(32).isEqualTo(Tokens.hash("abc"));
		assertThat(Tokens.hashHex("abc"))
			.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

}
