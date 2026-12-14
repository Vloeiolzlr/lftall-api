package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import jakarta.servlet.http.Cookie;

// #191 구단 이름이 이메일 아이디로 공개되지 않게: 가입 때 구단 이름 필수 → 구단 정보 폼을 저장해야 공고를 올림
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrgNameFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 구단_가입은_이름이_있어야_한다() throws Exception {
		for (String name : new String[] { null, "", "   " }) {
			mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signupJson("noname@lftall.gg", name)))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("ORG_NAME_REQUIRED"));
		}
		// 계정도 구단 줄도 안 생김
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = 'noname@lftall.gg'", Integer.class)).isZero();

		// 선수는 그대로 (닉네임이 비면 이메일 앞부분 + 숫자)
		mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"name-player@lftall.gg","password":"Passw0rd!23","role":"PLAYER","agreedToTerms":true}"""))
				.andExpect(status().isCreated());
	}

	@Test
	void 구단_정보를_저장해야_공고를_올린다() throws Exception {
		Cookie org = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content(signupJson("org-gate@lftall.gg", "Gate Org")))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");

		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content(POSTING))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ORG_PROFILE_REQUIRED"));
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM postings p JOIN orgs o ON o.id = p.org_id WHERE o.name = 'Gate Org'""", Integer.class))
				.isZero();

		// 구단 정보 폼 저장 (OrgOnboardingForm 모양) → 이제 올라감
		mvc.perform(post("/api/orgs").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"Gate Org","level":"AMATEUR","game":"OW2","league":"AMATEUR","region":"KR","founded":"2024",
				 "intro":"","discord":"gate#0001","email":"","links":[],"verify":"LATER"}"""))
				.andExpect(status().isOk());
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content(POSTING))
				.andExpect(status().isCreated());

		// 같은 DB 를 쓰는 다른 테스트의 "공고 0개" 확인이 흔들리지 않게 치움
		jdbc.update("DELETE FROM postings WHERE org_id = (SELECT id FROM orgs WHERE name = 'Gate Org')");
	}

	private static String signupJson(String email, String orgName) {
		return """
				{"email":"%s","password":"Passw0rd!23","role":"ORG",%s"gameTitles":["OW2"],"agreedToTerms":true}"""
				.formatted(email, orgName == null ? "" : "\"orgName\":\"" + orgName + "\",");
	}

	private static final String POSTING = """
			{"title":"탱커 구합니다","level":"AMATEUR","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"다이아",
			 "career":"무관","employmentType":"정규","region":"한국","deadline":"","always":true,
			 "discord":"gate#0001","email":"","status":"OPEN",
			 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"같이 할 탱커를 찾습니다.","items":[""]}]}""";

}
