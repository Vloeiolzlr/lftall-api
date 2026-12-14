package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.common.mail.Mailer;
import com.lftall.notification.DeliveryService;

import jakarta.servlet.http.Cookie;

// L-4 (#161) 회원 언어: 가입 때 locale 저장 · 설정에서 바꾸기, 영어 회원은 알림 · 이메일이 영어 + 링크 /en,
// 한국어 회원은 그대로. 가입 코드 · 비밀번호 재설정 메일도 언어대로
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class LocaleFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Mailer mailer;

	@Autowired
	DeliveryService deliveries;

	/** 공고 목록 테스트가 이 테스트 공고를 세지 않게 */
	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'Lang %')");
	}

	@Test
	void 가입_언어_저장과_설정에서_바꾸기() throws Exception {
		Cookie ko = signup("lang-ko@lftall.gg", "PLAYER", "LangKo", null);
		Cookie en = signup("lang-en@lftall.gg", "PLAYER", "LangEn", "en");
		mvc.perform(get("/api/me/settings").cookie(ko)).andExpect(jsonPath("$.locale").value("ko"));
		mvc.perform(get("/api/me/settings").cookie(en)).andExpect(jsonPath("$.locale").value("en"));

		locale(null, "en").andExpect(status().isUnauthorized());
		locale(ko, "ja").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		locale(ko, "en").andExpect(status().isNoContent());
		mvc.perform(get("/api/me/settings").cookie(ko)).andExpect(jsonPath("$.locale").value("en"));
		locale(ko, "ko").andExpect(status().isNoContent());
		mvc.perform(get("/api/me/settings").cookie(ko)).andExpect(jsonPath("$.locale").value("ko"));

		// 가입 화면에서 모르는 언어 값은 400
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"lang-bad@lftall.gg","password":"Passw0rd!23","role":"PLAYER","nickname":"LangBad",
				 "agreedToTerms":true,"locale":"jp"}"""))
				.andExpect(status().isBadRequest());
	}

	@Test
	void 영어_회원은_영어_알림과_이메일_한국어_회원은_그대로() throws Exception {
		Cookie enOrg = signup("lang-en-org@lftall.gg", "ORG", "Lang EnOrg", "en");
		Cookie koOrg = signup("lang-ko-org@lftall.gg", "ORG", "Lang KoOrg", null);
		Cookie player = signup("lang-player@lftall.gg", "PLAYER", "LangPlayer", null);
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"그랜드마스터 3","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
		for (Cookie org : new Cookie[] { enOrg, koOrg }) {
			mvc.perform(patch("/api/me/settings/alerts").cookie(org).contentType(MediaType.APPLICATION_JSON)
					.content("{\"alertId\":\"POSTING\",\"channel\":\"email\",\"on\":true}"))
					.andExpect(status().isNoContent());
		}
		String enPosting = posting(enOrg, "Lang 영입");
		String koPosting = posting(koOrg, "Lang 모집");
		apply(player, enPosting);
		apply(player, koPosting);

		// 사이트 알림: 영어 회원은 영어 제목 · 값 이름 · 버튼, 링크는 언어 없는 주소 그대로 (웹이 화면 언어로 엶)
		mvc.perform(get("/api/notifications").cookie(enOrg))
				.andExpect(jsonPath("$[0].title").value("New applicant for “Lang 영입”"))
				.andExpect(jsonPath("$[0].body").value("LangPlayer · Tank · Grandmaster 3"))
				.andExpect(jsonPath("$[0].cta").value("View applicants"))
				.andExpect(jsonPath("$[0].href").value("/me/org/postings/" + enPosting + "/applicants"));
		mvc.perform(get("/api/notifications").cookie(koOrg))
				.andExpect(jsonPath("$[0].title").value("「Lang 모집」에 새 지원자가 있어요"))
				.andExpect(jsonPath("$[0].body").value("LangPlayer · 탱커 · 그랜드마스터 3"))
				.andExpect(jsonPath("$[0].cta").value("지원자 보기"));

		// 이메일: 영어 회원은 영어 안내 + /en 링크, 한국어 회원은 그대로
		deliveries.sendDue();
		assertThat(mailer.sentTo("lang-en-org@lftall.gg")).hasSize(1).first().satisfies(m -> {
			assertThat(m.subject()).isEqualTo("[LFTALL] New applicant for “Lang 영입”");
			assertThat(m.text()).contains("View applicants: http://localhost:3000/en/me/org/postings/" + enPosting);
			assertThat(m.html()).contains("You can turn off email alerts in notification settings.");
		});
		assertThat(mailer.sentTo("lang-ko-org@lftall.gg")).hasSize(1).first().satisfies(m -> {
			assertThat(m.subject()).isEqualTo("[LFTALL] 「Lang 모집」에 새 지원자가 있어요");
			assertThat(m.text()).contains("지원자 보기: http://localhost:3000/me/org/postings/" + koPosting);
			assertThat(m.html()).contains("알림 설정에서 이메일 알림을 끌 수 있어요.");
		});
	}

	@Test
	void 가입_코드와_비밀번호_재설정_메일도_언어대로() throws Exception {
		mvc.perform(post("/api/auth/signup/code").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"lang-code-en@lftall.gg\",\"locale\":\"en\"}")).andExpect(status().isNoContent());
		assertThat(mailer.sentTo("lang-code-en@lftall.gg")).hasSize(1).first().satisfies(m -> {
			assertThat(m.subject()).matches("\\[LFTALL\\] Verification code \\d{6}");
			assertThat(m.text()).contains("sign-up screen");
		});
		mvc.perform(post("/api/auth/signup/code").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"lang-code-ko@lftall.gg\"}")).andExpect(status().isNoContent());
		assertThat(mailer.sentTo("lang-code-ko@lftall.gg").getFirst().subject()).matches("\\[LFTALL\\] 인증 코드 \\d{6}");

		signup("lang-reset@lftall.gg", "PLAYER", "LangReset", "en");
		mvc.perform(post("/api/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"lang-reset@lftall.gg\"}")).andExpect(status().isNoContent());
		assertThat(mailer.sentTo("lang-reset@lftall.gg")).hasSize(1).first().satisfies(m -> {
			assertThat(m.subject()).isEqualTo("[LFTALL] Reset your LFTALL password");
			assertThat(m.text()).contains("Hi LangReset,").contains("http://localhost:3000/en/reset?token=");
		});
	}

	// ─────────── 도우미 ───────────

	private Cookie signup(String email, String role, String name, String locale) throws Exception {
		String who = "ORG".equals(role) ? "\"orgName\":\"%s\",\"gameTitles\":[\"OW2\"]".formatted(name)
				: "\"nickname\":\"%s\"".formatted(name);
		String lang = locale == null ? "" : ",\"locale\":\"%s\"".formatted(locale);
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"%s",%s,"agreedToTerms":true%s}"""
				.formatted(email, role, who, lang)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
		TestOrgs.ready(jdbc, email);
		return c;
	}

	private ResultActions locale(Cookie who, String locale) throws Exception {
		var req = patch("/api/me/settings/locale").contentType(MediaType.APPLICATION_JSON)
				.content("{\"locale\":\"%s\"}".formatted(locale));
		return mvc.perform(who == null ? req : req.cookie(who));
	}

	private String posting(Cookie org, String title) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
						 "career":"무관","employmentType":"정규","region":"한국","always":true,
						 "discord":"lang#0001","blocks":[]}""".formatted(title)))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.postingId");
	}

	private void apply(Cookie player, String postingId) throws Exception {
		mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hi\"}"))
				.andExpect(status().isCreated());
	}

}
