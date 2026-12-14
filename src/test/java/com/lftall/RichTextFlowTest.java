package com.lftall;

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

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

// 통합 테스트: 글 편집기 HTML (#136) — 위험한 태그는 지우고, 글자 수는 보이는 글자로, 평문은 그대로
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RichTextFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// 다른 테스트의 목록 개수에 안 섞이게
	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE '%Rich%')");
	}

	@Test
	void 공고_설명_블록과_질문_설명은_허용_태그만_남는다() throws Exception {
		Cookie org = signupOrg("rich-org@lftall.gg", "Rich Esports");

		String blocks = """
				[{"kind":"text","heading":"소개","body":"<p><strong>굵게</strong><script>alert(1)</script></p><p onclick=\\"x()\\">둘째 줄</p>"}]""";
		String questions = """
				[{"type":"SHORT","title":"배틀태그","help":"<p>예: <em>Sora#31245</em><img src=x onerror=alert(1)></p>","required":true}]""";
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(blocks, questions)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		String postingId = JsonPath.read(body, "$.postingId");

		mvc.perform(get("/api/postings/" + postingId))
				.andExpect(jsonPath("$.sections[0].body").value("<p><strong>굵게</strong></p><p>둘째 줄</p>"))
				.andExpect(jsonPath("$.questions[0].help").value("<p>예: <em>Sora#31245</em></p>"))
				// 목록 카드 설명은 태그를 뺀 글
				.andExpect(jsonPath("$.description").value("굵게\n둘째 줄"));
	}

	@Test
	void 공고_블록_5000자는_보이는_글자로_센다() throws Exception {
		Cookie org = signupOrg("rich-org-b@lftall.gg", "Rich Bravo");

		// 태그 포함하면 5000자가 넘지만 보이는 글자는 5000 → 됨
		String ok = "<p><strong>" + "가".repeat(5000) + "</strong></p>";
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(textBlock(ok), "[]")))
				.andExpect(status().isCreated());

		// 보이는 글자 5001 → 400
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(textBlock("<p>" + "가".repeat(5001) + "</p>"), "[]")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void 선수_소개_HTML_은_정리되고_평문은_그대로() throws Exception {
		Cookie me = signupPlayer("rich-player@lftall.gg", "RichOne");

		mvc.perform(patch("/api/players/me").cookie(me).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"bio":"<p><span data-color=\\"red\\">빨강</span> <a href=\\"javascript:alert(1)\\">x</a></p>"}"""))
				.andExpect(status().isOk());
		mvc.perform(get("/api/players/me").cookie(me))
				.andExpect(jsonPath("$.bio").value(
						"<p><span data-color=\"red\">빨강</span> <a rel=\"noopener noreferrer nofollow ugc\" target=\"_blank\">x</a></p>"));

		// 예전 평문 (줄바꿈 · 꺾쇠 포함) → 그대로
		mvc.perform(patch("/api/players/me").cookie(me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"bio\":\"첫 줄\\n둘째 줄 <3\"}"))
				.andExpect(status().isOk());
		mvc.perform(get("/api/players/me").cookie(me))
				.andExpect(jsonPath("$.bio").value("첫 줄\n둘째 줄 <3"));
	}

	// ─────────── 도우미 ───────────

	private static String textBlock(String html) {
		return "[{\"kind\":\"text\",\"heading\":\"소개\",\"body\":\"" + html.replace("\"", "\\\"") + "\"}]";
	}

	private static String form(String blocks, String questions) {
		return """
				{"title":"Rich 영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"rich#0001",
				 "blocks":%s,"questions":%s}""".formatted(blocks, questions);
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
		TestOrgs.ready(jdbc, email);
		return c;
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
