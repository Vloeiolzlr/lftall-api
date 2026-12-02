package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.web.servlet.MockMvc;

import com.lftall.auth.OAuthCookieRepository;
import com.lftall.auth.OAuthLoginHandler;

import jakarta.servlet.http.Cookie;

// 주최자(HOST) 회원 종류 (#142): 이메일 가입 · 소셜 첫 가입 · 선수/구단 기능 막힘 · 설정
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class HostRoleFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	OAuthLoginHandler handler;

	@Autowired
	JdbcTemplate jdbc;

	private static final String SIGNUP = """
			{"email":"%s","password":"Passw0rd!23","role":"HOST",%s"agreedToTerms":true}
			""";

	@Test
	void 주최자로_가입하면_HOST_이고_선수_구단_기능은_막힌다() throws Exception {
		// 주최자 이름 없으면 400
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content(SIGNUP.formatted("host0@lftall.gg", "")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

		var res = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content(SIGNUP.formatted("host@lftall.gg", "\"hostName\":\"Weekly Cup\",")))
				.andExpect(status().isCreated())
				.andExpect(cookie().value("lftall_role", "HOST"))
				.andExpect(jsonPath("$.role").value("HOST"))
				.andExpect(jsonPath("$.user.displayName").value("Weekly Cup"))
				.andReturn().getResponse();
		Cookie session = res.getCookie("lftall_session");

		mvc.perform(get("/api/auth/me").cookie(session))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.role").value("HOST"));

		// 선수 프로필 · 구단 줄은 없음
		assertThat(jdbc.queryForObject("""
				SELECT (SELECT count(*) FROM player_profiles p WHERE p.user_id = u.id)
				     + (SELECT count(*) FROM orgs o WHERE o.owner_user_id = u.id)
				  FROM users u WHERE u.email = 'host@lftall.gg'""", Integer.class)).isZero();

		// 선수 · 구단 전용은 다른 역할과 같은 응답
		mvc.perform(get("/api/players/me").cookie(session)).andExpect(status().isNotFound());
		mvc.perform(get("/api/orgs/me").cookie(session))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_ORG"));

		// 설정: 주최자 라벨 + 공지 · 신고 스위치
		mvc.perform(get("/api/me/settings").cookie(session))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.roleLabel").value("주최자"));
	}

	@Test
	void 소셜_첫_가입에_role_HOST_를_주면_주최자() throws Exception {
		Map<String, Object> google = Map.of("sub", "g-host-1", "email", "host-g@lftall.test", "email_verified", true,
				"name", "Sunday League");
		var user = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("OAUTH2_USER")), google, "sub");
		var token = new OAuth2AuthenticationToken(user, user.getAuthorities(), "google");

		var req = new MockHttpServletRequest();
		req.setCookies(new Cookie("lftall_oauth_role", "HOST"));
		var res = new MockHttpServletResponse();
		handler.onAuthenticationSuccess(req, res, token);

		assertThat(res.getRedirectedUrl()).isEqualTo("http://localhost:3000/");
		assertThat(res.getCookie("lftall_role").getValue()).isEqualTo("HOST");
		assertThat(res.getCookie("lftall_oauth_role").getMaxAge()).isZero(); // 쓰고 바로 지움
		assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = 'host-g@lftall.test'", String.class))
				.isEqualTo("HOST");
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM player_profiles p JOIN users u ON u.id = p.user_id
				 WHERE u.email = 'host-g@lftall.test'""", Integer.class)).isZero();

		// 이미 가입한 회원은 role 을 줘도 그대로
		jdbc.update("INSERT INTO users (email, role, display_name) VALUES ('old-p@lftall.test', 'PLAYER', '기존')");
		var again = new MockHttpServletRequest();
		again.setCookies(new Cookie("lftall_oauth_role", "HOST"));
		var u2 = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("OAUTH2_USER")),
				Map.of("sub", "g-old-1", "email", "old-p@lftall.test", "email_verified", true, "name", "기존"), "sub");
		handler.onAuthenticationSuccess(again, new MockHttpServletResponse(),
				new OAuth2AuthenticationToken(u2, u2.getAuthorities(), "google"));
		assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = 'old-p@lftall.test'", String.class))
				.isEqualTo("PLAYER");

		// 소셜로 고를 수 있는 건 PLAYER · HOST 만
		assertThat(OAuthCookieRepository.safeRole("host")).hasToString("HOST");
		assertThat(OAuthCookieRepository.safeRole("ORG")).isNull();
		assertThat(OAuthCookieRepository.safeRole("ADMIN")).isNull();
	}

}
