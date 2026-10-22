package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.lftall.auth.EmailCodeService;
import com.lftall.auth.OAuthLoginHandler;
import com.lftall.common.mail.Mailer;

// #104 통합 테스트: 가입 6자리 코드 / 예전 이메일 회원 로그인 때 인증 / 소셜 자동 연결 구멍
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EmailVerifyFlowTest {

	private static final Pattern CODE = Pattern.compile("인증 코드 (\\d{6})");

	@Autowired
	MockMvc mvc;

	@Autowired
	Mailer mailer;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	OAuthLoginHandler oauth;

	@Autowired
	EmailCodeService codes;

	// 다른 테스트와 같은 앱을 같이 써서, 이 테스트 동안만 코드 확인을 켬 (테스트 설정은 false)
	@BeforeEach
	void codeOn() {
		ReflectionTestUtils.setField(codes, "required", true);
	}

	@AfterEach
	void codeOff() {
		ReflectionTestUtils.setField(codes, "required", false);
	}

	@Test
	void 메일로_받은_코드가_있어야_가입된다() throws Exception {
		String email = "verify1@lftall.gg";
		// 코드 없이 → 400
		signup(email, null).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("EMAIL_CODE_REQUIRED"));

		// 코드 받기 → 메일 1통, 바로 또 → 429
		code(email).andExpect(status().isNoContent());
		code(email).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("EMAIL_CODE_TOO_SOON"));
		assertThat(mailer.sentTo(email)).hasSize(1);
		String code = lastCode(email);

		// 틀린 코드 → 400 (남은 횟수), 맞는 코드 → 201
		signup(email, wrong(code)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("EMAIL_CODE_INVALID"))
				.andExpect(jsonPath("$.message").value("코드가 맞지 않아요 (4번 남음)"));
		signup(email, code).andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT email_verified_at IS NOT NULL FROM users WHERE email = ?", Boolean.class,
				email)).isTrue();

		// 가입된 이메일은 코드 요청부터 409
		code(email).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
	}

	@Test
	void 다섯_번_틀리면_코드를_다시_받아야_한다() throws Exception {
		String email = "verify2@lftall.gg";
		code(email).andExpect(status().isNoContent());
		String code = lastCode(email);
		for (int i = 0; i < 4; i++) {
			signup(email, wrong(code)).andExpect(jsonPath("$.code").value("EMAIL_CODE_INVALID"));
		}
		signup(email, wrong(code)).andExpect(jsonPath("$.code").value("EMAIL_CODE_EXPIRED"));
		// 맞는 코드도 이제는 안 됨
		signup(email, code).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMAIL_CODE_EXPIRED"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email)).isZero();
	}

	@Test
	void 가입이_다른_이유로_실패하면_코드는_다시_쓸_수_있다() throws Exception {
		jdbc.update("INSERT INTO users (email, role, display_name, email_verified_at) VALUES ('nick@lftall.gg', 'PLAYER', '겹침닉', now())");
		jdbc.update("""
				INSERT INTO player_profiles (user_id, nickname)
				SELECT id, '겹침닉' FROM users WHERE email = 'nick@lftall.gg'""");
		String email = "verify3@lftall.gg";
		code(email).andExpect(status().isNoContent());
		String code = lastCode(email);
		signup(email, code, "겹침닉").andExpect(status().isConflict());
		signup(email, code, "새닉네임").andExpect(status().isCreated());
	}

	@Test
	void 인증_전에_가입한_이메일_회원은_로그인_때_코드로_한_번_인증() throws Exception {
		String email = "old@lftall.gg";
		code(email).andExpect(status().isNoContent());
		signup(email, lastCode(email)).andExpect(status().isCreated());
		jdbc.update("UPDATE users SET email_verified_at = NULL WHERE email = ?", email); // 예전 회원 흉내
		jdbc.update("UPDATE email_codes SET created_at = created_at - interval '2 minutes' WHERE email = ?", email); // 1분 제한 지나게
		int before = mailer.sentTo(email).size(); // 가입 코드 메일 1통

		// 비밀번호가 틀리면 그냥 401 (코드 메일 없음)
		login(email, "Wrong123!", null).andExpect(status().isUnauthorized());
		assertThat(mailer.sentTo(email)).hasSize(before);

		// 맞으면 403 + 코드 메일. 바로 또 눌러도 403 (메일은 1통)
		login(email, "Abcd123!", null).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("EMAIL_VERIFY_REQUIRED"));
		login(email, "Abcd123!", null).andExpect(status().isForbidden());
		assertThat(mailer.sentTo(email)).hasSize(before + 1);
		String code = lastCode(email);

		login(email, "Abcd123!", wrong(code)).andExpect(jsonPath("$.code").value("EMAIL_CODE_INVALID"));
		login(email, "Abcd123!", code).andExpect(status().isOk());
		// 다음부터는 코드 없이
		login(email, "Abcd123!", null).andExpect(status().isOk());
	}

	@Test
	void 인증_안된_비밀번호_계정에_구글이_연결되면_비밀번호와_로그인을_끊는다() throws Exception {
		String email = "victim@lftall.gg";
		// 남이 먼저 비밀번호로 만들어 둔 계정 (인증 안 됨)
		code(email).andExpect(status().isNoContent());
		signup(email, lastCode(email)).andExpect(status().isCreated());
		jdbc.update("UPDATE users SET email_verified_at = NULL WHERE email = ?", email);
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM sessions s JOIN users u ON u.id = s.user_id WHERE u.email = ?""", Integer.class, email))
				.isEqualTo(1);

		// 진짜 주인이 구글(확인된 이메일)로 로그인
		var res = google(Map.of("sub", "g-victim", "email", email, "email_verified", true, "name", "주인"));
		assertThat(res.getCookie("lftall_session")).isNotNull();
		assertThat(jdbc.queryForObject("SELECT password_hash IS NULL AND email_verified_at IS NOT NULL FROM users WHERE email = ?",
				Boolean.class, email)).isTrue();
		// 먼저 만든 사람의 세션은 끊기고 주인 세션만
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM sessions s JOIN users u ON u.id = s.user_id WHERE u.email = ?""", Integer.class, email))
				.isEqualTo(1);
		login(email, "Abcd123!", null).andExpect(status().isUnauthorized());
	}

	private MockHttpServletResponse google(Map<String, Object> attrs) throws Exception {
		var user = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("OAUTH2_USER")), attrs, "sub");
		var token = new OAuth2AuthenticationToken(user, user.getAuthorities(), "google");
		var res = new MockHttpServletResponse();
		oauth.onAuthenticationSuccess(new MockHttpServletRequest(), res, token);
		return res;
	}

	private ResultActions code(String email) throws Exception {
		return mvc.perform(post("/api/auth/signup/code").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\"}"));
	}

	private ResultActions signup(String email, String code) throws Exception {
		return signup(email, code, null);
	}

	private ResultActions signup(String email, String code, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Abcd123!","role":"PLAYER",%s"agreedToTerms":true%s}
				""".formatted(email, nickname == null ? "" : "\"nickname\":\"" + nickname + "\",",
				code == null ? "" : ",\"emailCode\":\"" + code + "\"")));
	}

	private ResultActions login(String email, String password, String code) throws Exception {
		return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"%s"%s}
				""".formatted(email, password, code == null ? "" : ",\"emailCode\":\"" + code + "\"")));
	}

	private String lastCode(String email) {
		List<Mailer.Mail> mails = mailer.sentTo(email);
		Matcher m = CODE.matcher(mails.getLast().subject());
		assertThat(m.find()).isTrue();
		return m.group(1);
	}

	/** 맞는 코드와 다른 6자리 */
	private static String wrong(String code) {
		return code.equals("000000") ? "111111" : "000000";
	}

}
