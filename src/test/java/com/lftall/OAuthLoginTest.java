package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

import com.lftall.auth.OAuthLoginHandler;

// 구글 · 디스코드에서 돌아온 뒤의 처리 (구글 · 디스코드 서버는 부르지 않고, 받은 프로필을 흉내 냄)
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OAuthLoginTest {

	@Autowired
	OAuthLoginHandler handler;

	@Autowired
	JdbcTemplate jdbc;

	private MockHttpServletResponse login(String provider, Map<String, Object> attrs, String nameKey) throws Exception {
		var user = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("OAUTH2_USER")), attrs, nameKey);
		var token = new OAuth2AuthenticationToken(user, user.getAuthorities(), provider);
		var res = new MockHttpServletResponse();
		handler.onAuthenticationSuccess(new MockHttpServletRequest(), res, token);
		return res;
	}

	@Test
	void 디스코드로_처음_로그인하면_PLAYER로_가입하고_두번째는_같은_회원() throws Exception {
		Map<String, Object> discord = Map.of("id", "111222333", "username", "haewol", "discriminator", "0",
				"global_name", "해월", "email", "haewol@discord.test", "verified", true);

		var first = login("discord", discord, "id");
		assertThat(first.getRedirectedUrl()).isEqualTo("http://localhost:3000/postings");
		assertThat(first.getCookie("lftall_session")).isNotNull();
		assertThat(first.getCookie("lftall_role").getValue()).isEqualTo("PLAYER");

		String handle = jdbc.queryForObject(
				"SELECT handle FROM user_identities WHERE provider = 'DISCORD' AND provider_user_id = '111222333'",
				String.class);
		assertThat(handle).isEqualTo("@haewol");

		// 소셜 첫 가입도 약관 동의 시각이 남음 (7-11)
		assertThat(jdbc.queryForObject("SELECT terms_agreed_at IS NOT NULL FROM users WHERE email = 'haewol@discord.test'",
				Boolean.class)).isTrue();

		// 선수 프로필 줄도 같이 만들어짐 (닉네임 = 디스코드 이름)
		assertThat(jdbc.queryForObject("""
				SELECT p.nickname FROM player_profiles p JOIN users u ON u.id = p.user_id
				WHERE u.email = 'haewol@discord.test'""", String.class)).isEqualTo("해월");

		login("discord", discord, "id");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = 'haewol@discord.test'", Integer.class))
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM player_profiles p JOIN users u ON u.id = p.user_id
				WHERE u.email = 'haewol@discord.test'""", Integer.class)).isEqualTo(1);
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
