package com.lftall.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.lftall.auth.SessionService.AuthSession;
import com.lftall.common.error.ApiException;

/** 선수 계정 확인 (#223) — 게시판 · 클랜 · 모집이 같이 씀 */
class AuthSessionTest {

	private static AuthSession as(User.Role role) {
		return new AuthSession(UUID.randomUUID(), UUID.randomUUID(), role);
	}

	private static String code(Runnable r) {
		try {
			r.run();
		}
		catch (ApiException e) {
			return e.code();
		}
		throw new AssertionError("ApiException 이 나와야 함");
	}

	@Test
	void 선수_계정만_쓸_수_있고_비로그인은_401() {
		assertThat(code(() -> AuthSession.requirePlayer(null))).isEqualTo("UNAUTHORIZED");
		assertThat(code(() -> AuthSession.requirePlayer(as(User.Role.ORG)))).isEqualTo("NOT_PLAYER");
		assertThat(code(() -> AuthSession.requirePlayer(as(User.Role.HOST)))).isEqualTo("NOT_PLAYER");
		assertThatCode(() -> AuthSession.requirePlayer(as(User.Role.PLAYER))).doesNotThrowAnyException();
	}

}
