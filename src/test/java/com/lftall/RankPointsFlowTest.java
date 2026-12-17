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

import jakarta.servlet.http.Cookie;

// #187 통합 테스트: 선수 랭크 점수(RR · LP) · 랭크 서버 — 저장 · 목록 · 정리 · 검증
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RankPointsFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// 다른 테스트의 목록 개수에 안 섞이게
	@AfterEach
	void 정리() {
		jdbc.update("UPDATE player_profiles SET listed = false WHERE nickname LIKE 'RankPt%'");
	}

	@Test
	void 레디언트_점수와_서버_저장() throws Exception {
		Cookie player = signupPlayer("rankpt-a@lftall.gg", "RankPtA");
		save(player, """
				{"gameTitle":"발로란트","position":"타격대","currentTier":"레디언트","rankPoints":812,"rankServer":"KR",
				 "level":"PRO","region":"KR"}""");

		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.rankPoints").value(812))
				.andExpect(jsonPath("$.rankServer").value("KR"));
		mvc.perform(get("/api/players"))
				.andExpect(jsonPath("$[?(@.nickname == 'RankPtA')].rankPoints").value(812))
				.andExpect(jsonPath("$[?(@.nickname == 'RankPtA')].rankServer").value("KR"));

		// 티어를 내리면 점수만 빠지고 서버는 남음
		save(player, "{\"currentTier\":\"다이아몬드\",\"tierDivision\":\"3\"}");
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.rankPoints").doesNotExist())
				.andExpect(jsonPath("$.rankServer").value("KR"));
	}

	@Test
	void 점수_못_받는_티어와_오버워치는_비움() throws Exception {
		Cookie player = signupPlayer("rankpt-b@lftall.gg", "RankPtB");
		// 골드는 점수 안 받음
		save(player, """
				{"gameTitle":"발로란트","position":"감시자","currentTier":"골드","rankPoints":300,"rankServer":"AP",
				 "level":"AMATEUR","region":"ASIA"}""");
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.rankPoints").doesNotExist())
				.andExpect(jsonPath("$.rankServer").value("AP"));

		// 오버워치로 바꾸면 서버도 빠짐
		save(player, "{\"gameTitle\":\"오버워치 2\",\"position\":\"지원\",\"currentTier\":\"챔피언\",\"rankPoints\":100}");
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.rankPoints").doesNotExist())
				.andExpect(jsonPath("$.rankServer").doesNotExist());

		// 롤 챌린저는 LP 받음
		save(player, """
				{"gameTitle":"리그 오브 레전드","position":"미드","currentTier":"챌린저","rankPoints":1500,"rankServer":"OTHER"}""");
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.rankPoints").value(1500))
				.andExpect(jsonPath("$.rankServer").value("OTHER"));
	}

	@Test
	void 잘못된_값은_400() throws Exception {
		Cookie player = signupPlayer("rankpt-c@lftall.gg", "RankPtC");
		bad(player, """
				{"gameTitle":"발로란트","currentTier":"레디언트","rankPoints":10000}""");
		// 숫자 칸에 글자 → JSON 형식 오류 (#205 부터 BAD_REQUEST)
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"발로란트","currentTier":"레디언트","rankPoints":"812"}"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("BAD_REQUEST"));
		// 롤에는 AP 서버가 없음
		bad(player, """
				{"gameTitle":"리그 오브 레전드","currentTier":"마스터","rankServer":"AP"}""");
	}

	// ─────────── 도우미 ───────────

	private void save(Cookie player, String json) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content(json))
				.andExpect(status().isOk());
	}

	private void bad(Cookie player, String json) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content(json))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
