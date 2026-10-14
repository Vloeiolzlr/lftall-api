package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import jakarta.servlet.http.Cookie;

// 2단계 통합 테스트: 가입 → 쿠키 → me → 로그아웃 → 로그인 실패 · 성공
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthFlowTest {

	@Autowired
	MockMvc mvc;

	private static final String SIGNUP = """
			{"email":"flow@lftall.gg","password":"Passw0rd!23","role":"PLAYER","nickname":"플로우","agreedToTerms":true}
			""";

	@Test
	void 가입_me_로그아웃_로그인() throws Exception {
		// 가입 → 201 + 쿠키 두 개 + AuthTokens
		var signup = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(SIGNUP))
				.andExpect(status().isCreated())
				.andExpect(cookie().httpOnly("lftall_session", true))
				.andExpect(cookie().value("lftall_role", "PLAYER"))
				.andExpect(jsonPath("$.role").value("PLAYER"))
				.andExpect(jsonPath("$.accessToken").isNotEmpty())
				.andExpect(jsonPath("$.user.displayName").value("플로우"))
				.andExpect(jsonPath("$.user.provider").value("email"))
				.andReturn().getResponse();
		Cookie session = signup.getCookie("lftall_session");
		assertThat(session).isNotNull();

		// 같은 이메일 (대소문자만 다름) → 409
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content(SIGNUP.replace("flow@", "FLOW@")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));

		// 쿠키로 me → 200, Bearer 로도 200
		mvc.perform(get("/api/auth/me").cookie(session))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.user.email").value("flow@lftall.gg"));
		mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + session.getValue()))
				.andExpect(status().isOk());

		// 로그아웃 → 같은 쿠키로 me → 401
		mvc.perform(post("/api/auth/logout").cookie(session))
				.andExpect(status().isNoContent())
				.andExpect(cookie().maxAge("lftall_session", 0));
		mvc.perform(get("/api/auth/me").cookie(session))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		// 비밀번호 틀림 → 401, 맞음 → 200
		mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"flow@lftall.gg\",\"password\":\"wrong-pass\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
		mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"flow@lftall.gg\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andExpect(cookie().exists("lftall_session"));
	}

	@Test
	void 가입_검증_실패는_400_fields() throws Exception {
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"not-email\",\"password\":\"short\",\"role\":\"PLAYER\",\"agreedToTerms\":true}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
				.andExpect(jsonPath("$.fields.email").exists())
				.andExpect(jsonPath("$.fields.password").exists());
	}

	@Test
	void 비밀번호는_영문_숫자_특수문자_모두() throws Exception {
		String body = "{\"email\":\"rule@lftall.gg\",\"password\":\"%s\",\"role\":\"PLAYER\",\"agreedToTerms\":true}";
		// 숫자만 · 기호 없음 · 73자 → 400
		for (String pw : new String[] { "12345678", "Abcd1234", "Aa1!" + "x".repeat(69) }) {
			mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body.formatted(pw)))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
					.andExpect(jsonPath("$.fields.password").exists());
		}
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body.formatted("Abcd123!")))
				.andExpect(status().isCreated());
	}

}
