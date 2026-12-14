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
import org.springframework.test.web.servlet.ResultActions;

import com.lftall.auth.OAuthLoginHandler;

import jakarta.servlet.http.Cookie;

// 구글 · 디스코드에서 돌아온 뒤의 처리 (구글 · 디스코드 서버는 부르지 않고, 받은 프로필을 흉내 냄)
// 처음이면 계정 대신 가입 대기 → /signup/social 에서 회원 종류를 고르면 가입 (#154)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OAuthLoginTest {

	@Autowired
	OAuthLoginHandler handler;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	private MockHttpServletResponse login(String provider, Map<String, Object> attrs, String nameKey) throws Exception {
		var user = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("OAUTH2_USER")), attrs, nameKey);
		var token = new OAuth2AuthenticationToken(user, user.getAuthorities(), provider);
		var res = new MockHttpServletResponse();
		handler.onAuthenticationSuccess(new MockHttpServletRequest(), res, token);
		return res;
	}

	private ResultActions finish(Cookie pending, String body) throws Exception {
		return mvc.perform(post("/api/auth/oauth/signup").cookie(pending).contentType(MediaType.APPLICATION_JSON)
				.content(body));
	}

	private int count(String sql) {
		return jdbc.queryForObject(sql, Integer.class);
	}

	@Test
	void 디스코드로_처음_오면_가입_대기_후_선수를_고르면_가입하고_두번째는_바로_로그인() throws Exception {
		Map<String, Object> discord = Map.of("id", "111222333", "username", "haewol", "discriminator", "0",
				"global_name", "해월", "email", "haewol@discord.test", "verified", true);

		var first = login("discord", discord, "id");
		assertThat(first.getRedirectedUrl()).isEqualTo("http://localhost:3000/signup/social");
		assertThat(first.getCookie("lftall_session")).isNull();
		Cookie pending = first.getCookie("lftall_oauth_signup");
		assertThat(pending).isNotNull();
		// 아직 계정 없음
		assertThat(count("SELECT count(*) FROM users WHERE email = 'haewol@discord.test'")).isZero();

		// 고르는 화면 미리 채우기
		mvc.perform(get("/api/auth/oauth/signup").cookie(pending))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.provider").value("DISCORD"))
				.andExpect(jsonPath("$.email").value("haewol@discord.test"))
				.andExpect(jsonPath("$.name").value("해월"))
				.andExpect(jsonPath("$.role").doesNotExist());

		// 약관 동의 없으면 400
		finish(pending, "{\"role\":\"PLAYER\",\"agreedToTerms\":false}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("TERMS_REQUIRED"));

		// 닉네임을 비우면 디스코드 이름
		finish(pending, "{\"role\":\"PLAYER\",\"agreedToTerms\":true}")
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.role").value("PLAYER"))
				.andExpect(jsonPath("$.user.provider").value("discord"))
				.andExpect(cookie().value("lftall_role", "PLAYER"))
				.andExpect(cookie().maxAge("lftall_oauth_signup", 0));

		assertThat(jdbc.queryForObject(
				"SELECT handle FROM user_identities WHERE provider = 'DISCORD' AND provider_user_id = '111222333'",
				String.class)).isEqualTo("@haewol");
		assertThat(jdbc.queryForObject("""
				SELECT terms_agreed_at IS NOT NULL AND email_verified_at IS NOT NULL AND password_hash IS NULL
				  FROM users WHERE email = 'haewol@discord.test'""", Boolean.class)).isTrue();
		assertThat(jdbc.queryForObject("""
				SELECT p.nickname FROM player_profiles p JOIN users u ON u.id = p.user_id
				WHERE u.email = 'haewol@discord.test'""", String.class)).isEqualTo("해월");
		// 대기 줄은 지워짐 → 같은 쿠키로 다시 못 씀
		assertThat(count("SELECT count(*) FROM oauth_signups WHERE provider_user_id = '111222333'")).isZero();
		finish(pending, "{\"role\":\"PLAYER\",\"agreedToTerms\":true}")
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("OAUTH_SIGNUP_EXPIRED"));

		// 두 번째는 대기 없이 바로 로그인
		var second = login("discord", discord, "id");
		assertThat(second.getRedirectedUrl()).isEqualTo("http://localhost:3000/postings");
		assertThat(second.getCookie("lftall_role").getValue()).isEqualTo("PLAYER");
		assertThat(count("SELECT count(*) FROM users WHERE email = 'haewol@discord.test'")).isEqualTo(1);
	}

	@Test
	void 구단을_고르면_구단_계정과_구단_줄이_생긴다() throws Exception {
		var first = login("google", Map.of("sub", "g-org-1", "email", "org-g@lftall.test", "email_verified", true,
				"name", "김구글"), "sub");
		Cookie pending = first.getCookie("lftall_oauth_signup");

		// 관리자는 못 고름
		finish(pending, "{\"role\":\"ADMIN\",\"agreedToTerms\":true}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_ROLE"));

		// 구단 이름을 비우면 소셜 이름으로 채우지 않고 400 (#191)
		finish(pending, "{\"role\":\"ORG\",\"orgName\":\" \",\"gameTitles\":[\"VAL\"],\"agreedToTerms\":true}")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("ORG_NAME_REQUIRED"));

		finish(pending, """
				{"role":"ORG","orgName":"Team Dawn","gameTitles":["VAL"],"agreedToTerms":true}
				""")
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.role").value("ORG"))
				.andExpect(jsonPath("$.user.displayName").value("Team Dawn"))
				.andExpect(cookie().value("lftall_role", "ORG"));

		assertThat(jdbc.queryForObject("""
				SELECT o.name || ':' || array_to_string(o.games, ',') FROM orgs o JOIN users u ON u.id = o.owner_user_id
				 WHERE u.email = 'org-g@lftall.test'""", String.class)).isEqualTo("Team Dawn:VAL");
		assertThat(count("""
				SELECT count(*) FROM player_profiles p JOIN users u ON u.id = p.user_id
				 WHERE u.email = 'org-g@lftall.test'""")).isZero();
	}

	@Test
	void 대기가_30분_지났거나_쿠키가_없으면_404() throws Exception {
		var first = login("google", Map.of("sub", "g-late-1", "email", "late@lftall.test", "email_verified", true,
				"name", "늦음"), "sub");
		Cookie pending = first.getCookie("lftall_oauth_signup");
		jdbc.update("UPDATE oauth_signups SET created_at = now() - interval '1 hour', expires_at = now() - interval '1 minute' WHERE provider_user_id = 'g-late-1'");

		mvc.perform(get("/api/auth/oauth/signup").cookie(pending))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("OAUTH_SIGNUP_EXPIRED"));
		mvc.perform(get("/api/auth/oauth/signup")).andExpect(status().isNotFound());
		finish(pending, "{\"role\":\"PLAYER\",\"agreedToTerms\":true}").andExpect(status().isNotFound());
		assertThat(count("SELECT count(*) FROM users WHERE email = 'late@lftall.test'")).isZero();
	}

	@Test
	void 확인_안된_이메일로는_기존_회원에_연결하지_않는다() throws Exception {
		jdbc.update("INSERT INTO users (email, role, display_name) VALUES ('taken@lftall.test', 'PLAYER', '기존')");
		Map<String, Object> google = Map.of("sub", "g-999", "email", "taken@lftall.test", "email_verified", false,
				"name", "남");

		var res = login("google", google, "sub");
		assertThat(res.getRedirectedUrl()).isEqualTo("http://localhost:3000/login?error=OAUTH_EMAIL_UNVERIFIED");
		assertThat(res.getCookie("lftall_session")).isNull();
	}

}
