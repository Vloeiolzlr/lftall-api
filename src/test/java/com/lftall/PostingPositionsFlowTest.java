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

// #121 통합 테스트: 공고 여러 포지션 → 목록 · 상세 · 맞는 공고 · 지원 포지션 고르기 · 예전 폼(position 하나)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PostingPositionsFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// 다른 테스트의 목록 개수에 안 섞이게
	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE '%Multi%')");
	}

	@Test
	void 여러_포지션_공고와_지원() throws Exception {
		Cookie org = signupOrg("multi-org@lftall.gg", "Multi Esports");
		Cookie player = signupPlayer("multi-player@lftall.gg", "MultiHeal");
		completeProfile(player, "힐러");

		// 등록: 빈 값 · "all" · 중복은 버리고 보낸 순서대로 → position = 첫 포지션
		String postingId = create(org, """
				"positions":["탱커"," 딜러 ","all","","힐러","탱커"]""");
		mvc.perform(get("/api/postings/" + postingId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.position").value("탱커"))
				.andExpect(jsonPath("$.positions.length()").value(3))
				.andExpect(jsonPath("$.positions[1]").value("딜러"))
				.andExpect(jsonPath("$.positions[2]").value("힐러"));

		// 목록 ?position=힐러 → 나옴, 서포터 → 안 나옴
		mvc.perform(get("/api/postings?q=Multi&position=힐러"))
				.andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].positions.length()").value(3));
		mvc.perform(get("/api/postings?q=Multi&position=서포터"))
				.andExpect(jsonPath("$.totalElements").value(0));

		// 맞는 공고: 힐러 선수에게 나옴
		mvc.perform(get("/api/players/me/matches").cookie(player))
				.andExpect(jsonPath("$[?(@.postingId == '" + postingId + "')]").exists());

		// 지원: 포지션 없이 · 공고에 없는 포지션 → 400 INVALID_POSITION
		String base = "/api/postings/" + postingId + "/applications";
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_POSITION"));
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"\",\"position\":\"서포터\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_POSITION"));

		// 힐러로 지원 → 내 지원 · 구단 지원자 목록에 appliedPosition
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"힐러 지원합니다\",\"position\":\"힐러\"}"))
				.andExpect(status().isCreated());
		mvc.perform(get(base + "/me").cookie(player))
				.andExpect(jsonPath("$.appliedPosition").value("힐러"));
		mvc.perform(get("/api/org/postings/" + postingId + "/applications").cookie(org))
				.andExpect(jsonPath("$[0].position").value("힐러"))
				.andExpect(jsonPath("$[0].appliedPosition").value("힐러"));

		// 수정: positions 를 바꾸면 position 도 첫 포지션으로
		mvc.perform(patch("/api/postings/" + postingId).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("\"positions\":[\"딜러\"]")))
				.andExpect(status().isOk());
		mvc.perform(get("/api/postings/" + postingId))
				.andExpect(jsonPath("$.position").value("딜러"))
				.andExpect(jsonPath("$.positions.length()").value(1));
	}

	@Test
	void 예전_폼과_포지션_하나_공고() throws Exception {
		Cookie org = signupOrg("multi-org-b@lftall.gg", "Multi Bravo");
		Cookie player = signupPlayer("multi-player-b@lftall.gg", "MultiTank");
		completeProfile(player, "탱커");

		// positions 를 안 보내면 position 하나 → positions [탱커]
		String postingId = create(org, "\"position\":\"탱커\"");
		mvc.perform(get("/api/postings/" + postingId))
				.andExpect(jsonPath("$.positions.length()").value(1))
				.andExpect(jsonPath("$.positions[0]").value("탱커"));

		// 포지션 하나면 안 골라도 그 포지션
		mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isCreated());
		mvc.perform(get("/api/org/postings/" + postingId + "/applications").cookie(org))
				.andExpect(jsonPath("$[0].appliedPosition").value("탱커"));

		// 고른 게 하나도 없으면 400
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("\"positions\":[\"all\",\" \"]")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	// ─────────── 도우미 ───────────

	private String create(Cookie org, String positions) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form(positions)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
	}

	private static String form(String positions) {
		return """
				{"title":"Multi 영입","level":"PRO","game":"오버워치 2","kind":"PLAYER",%s,"tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"multi#0001","blocks":[]}"""
				.formatted(positions);
	}

	private void completeProfile(Cookie player, String position) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"%s","currentTier":"마스터","level":"PRO","region":"KR"}"""
				.formatted(position)))
				.andExpect(status().isOk());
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
