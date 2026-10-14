package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.lftall.common.mail.Mailer;

import jakarta.servlet.http.Cookie;

// 7-11 통합 테스트: 비밀번호 찾기 메일 → 재설정 → 모든 세션 끊김 → 새 비밀번호로 로그인 / 1회용 · 만료 / 소셜 계정
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PasswordResetFlowTest {

	private static final Pattern TOKEN = Pattern.compile("/reset\\?token=([A-Za-z0-9_-]+)");

	@Autowired
	MockMvc mvc;

	@Autowired
	Mailer mailer;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 메일_링크로_비밀번호를_바꾸면_새_비밀번호로_로그인() throws Exception {
		Cookie session = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"reset@lftall.gg","password":"Abcd123!","role":"PLAYER","nickname":"리셋","agreedToTerms":true}
				""")).andExpect(status().isCreated()).andReturn().getResponse().getCookie("lftall_session");

		// 없는 이메일도 204, 메일은 안 감
		forgot("nobody@lftall.gg").andExpect(status().isNoContent());
		assertThat(mailer.sentTo("nobody@lftall.gg")).isEmpty();

		// 가입된 이메일 → 메일 1통. 바로 또 누르면 204 지만 메일은 그대로 1통 (1분에 한 번)
		forgot("RESET@lftall.gg").andExpect(status().isNoContent());
		forgot("reset@lftall.gg").andExpect(status().isNoContent());
		assertThat(mailer.sentTo("reset@lftall.gg")).hasSize(1);
		String token = lastToken("reset@lftall.gg");

		// 규칙에 안 맞는 새 비밀번호 → 400 (링크는 아직 살아 있음)
		reset(token, "12345678").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
				.andExpect(jsonPath("$.fields.password").exists());

		reset(token, "NewPass9#").andExpect(status().isNoContent());

		// 로그인돼 있던 세션은 끊김, 옛 비밀번호 401, 새 비밀번호 200
		mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isUnauthorized());
		login("reset@lftall.gg", "Abcd123!").andExpect(status().isUnauthorized());
		login("reset@lftall.gg", "NewPass9#").andExpect(status().isOk());

		// 같은 링크 두 번 → 400
		reset(token, "Other123!").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("RESET_LINK_INVALID"));
	}

	@Test
	void 만료된_링크는_못_쓰고_소셜_계정은_비밀번호를_새로_만든다() throws Exception {
		// 구글 · 디스코드로만 가입한 회원 (비밀번호 없음)
		jdbc.update("INSERT INTO users (email, role, display_name) VALUES ('social-reset@lftall.gg', 'PLAYER', '소셜')");
		login("social-reset@lftall.gg", "Social12!").andExpect(status().isUnauthorized());

		forgot("social-reset@lftall.gg").andExpect(status().isNoContent());
		String expired = lastToken("social-reset@lftall.gg");
		// 30분이 지났다고 치기 (1분 제한도 같이 풀림)
		jdbc.update("""
				UPDATE password_resets SET created_at = now() - interval '1 hour', expires_at = now() - interval '30 minutes'
				 WHERE user_id = (SELECT id FROM users WHERE email = 'social-reset@lftall.gg')""");
		reset(expired, "Social12!").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("RESET_LINK_INVALID"));

		// 다시 요청 → 새 링크로 비밀번호 만들기 → 이메일 로그인 됨
		forgot("social-reset@lftall.gg").andExpect(status().isNoContent());
		String token = lastToken("social-reset@lftall.gg");
		assertThat(token).isNotEqualTo(expired);
		reset(token, "Social12!").andExpect(status().isNoContent());
		login("social-reset@lftall.gg", "Social12!").andExpect(status().isOk());
	}

	private ResultActions forgot(String email) throws Exception {
		return mvc.perform(post("/api/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\"}".formatted(email)));
	}

	private ResultActions reset(String token, String password) throws Exception {
		return mvc.perform(post("/api/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
				.content("{\"token\":\"%s\",\"password\":\"%s\"}".formatted(token, password)));
	}

	private ResultActions login(String email, String password) throws Exception {
		return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)));
	}

	/** 마지막 재설정 메일의 링크 토큰 */
	private String lastToken(String email) {
		List<Mailer.Mail> sent = mailer.sentTo(email);
		assertThat(sent).isNotEmpty();
		Mailer.Mail m = sent.getLast();
		assertThat(m.subject()).contains("비밀번호 재설정");
		Matcher t = TOKEN.matcher(m.text());
		assertThat(t.find()).isTrue();
		assertThat(m.text()).contains("http://localhost:3000/reset?token=");
		return t.group(1);
	}

}
