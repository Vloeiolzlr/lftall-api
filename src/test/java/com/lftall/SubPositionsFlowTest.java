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

// #128 통합 테스트: 선수 가능 포지션(겸용) 여러 개 → 저장 정리 · 목록 · 맞는 공고
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SubPositionsFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// 다른 테스트의 목록 개수에 안 섞이게
	@AfterEach
	void 정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'SubPos%')");
		jdbc.update("UPDATE player_profiles SET open_to_offers = false WHERE nickname LIKE 'SubPos%'");
	}

	@Test
	void 가능_포지션_저장과_맞는_공고() throws Exception {
		Cookie org = signupOrg("subpos-org@lftall.gg", "SubPos Esports");
		Cookie player = signupPlayer("subpos-player@lftall.gg", "SubPosA");

		// 쉼표 · 붙여 쓴 · · 겹침 · 주 포지션과 같은 값 → "전략가 · 척후대"
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"발로란트","position":"감시자","subPositions":"전략가, 감시자·척후대 · 전략가 ,",
				 "currentTier":"불멸","level":"PRO","region":"KR","openToOffers":true}"""))
				.andExpect(status().isOk());
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.position").value("감시자"))
				.andExpect(jsonPath("$.subPositions").value("전략가 · 척후대"));

		// 목록 한 줄에도 subPositions
		mvc.perform(get("/api/players"))
				.andExpect(jsonPath("$[?(@.nickname == 'SubPosA')].subPositions").value("전략가 · 척후대"));

		// 맞는 공고: 전략가 공고는 나오고, 타격대 공고는 안 나옴
		String smoke = create(org, "전략가");
		String duelist = create(org, "타격대");
		mvc.perform(get("/api/players/me/matches").cookie(player))
				.andExpect(jsonPath("$[?(@.postingId == '" + smoke + "')]").exists())
				.andExpect(jsonPath("$[?(@.postingId == '" + duelist + "')]").doesNotExist());

		// 비우면 빠짐 → 전략가 공고도 안 나옴
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"subPositions\":\" · \"}"))
				.andExpect(status().isOk());
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.subPositions").doesNotExist());
		mvc.perform(get("/api/players/me/matches").cookie(player))
				.andExpect(jsonPath("$[?(@.postingId == '" + smoke + "')]").doesNotExist());
	}

	@Test
	void 가능_포지션_100자_넘으면_400() throws Exception {
		Cookie player = signupPlayer("subpos-player-b@lftall.gg", "SubPosB");
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"subPositions\":\"" + "탑".repeat(101) + "\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	// ─────────── 도우미 ───────────

	private String create(Cookie org, String position) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"SubPos 영입","level":"PRO","game":"발로란트","kind":"PLAYER","positions":["%s"],
						 "tier":"all","employmentType":"정규","region":"한국","always":true,"discord":"subpos#0001",
						 "blocks":[]}""".formatted(position)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["VAL"],"agreedToTerms":true}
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
