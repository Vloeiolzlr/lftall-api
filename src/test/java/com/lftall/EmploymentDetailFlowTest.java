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

// 통합 테스트: 공고 고용 형태 '기타' + 직접 입력(employmentDetail) → 상세 · 목록 필터 · 수정 · 검사
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EmploymentDetailFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// 다른 테스트의 목록 개수에 안 섞이게
	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE '%Etc%')");
	}

	@Test
	void 기타_직접_입력_공고() throws Exception {
		Cookie org = signupOrg("etc-org@lftall.gg", "Etc Esports");

		// 등록: '기타' + 직접 입력 → 상세 · 목록에 그대로
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("기타", "\" 추후 정규 계약 \"")))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		String postingId = JsonPath.read(body, "$.postingId");
		mvc.perform(get("/api/postings/" + postingId))
				.andExpect(jsonPath("$.employmentType").value("기타"))
				.andExpect(jsonPath("$.employmentDetail").value("추후 정규 계약"));

		// 목록 ?type=기타 → 나옴, ?type=정규 → 안 나옴
		mvc.perform(get("/api/postings?q=Etc&type=기타"))
				.andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].employmentDetail").value("추후 정규 계약"));
		mvc.perform(get("/api/postings?q=Etc&type=정규"))
				.andExpect(jsonPath("$.totalElements").value(0));

		// 정규로 바꾸면 직접 입력은 버림 (응답에서 빠짐)
		mvc.perform(patch("/api/postings/" + postingId).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("정규", "\"남은 글\"")))
				.andExpect(status().isOk());
		mvc.perform(get("/api/postings/" + postingId))
				.andExpect(jsonPath("$.employmentType").value("정규"))
				.andExpect(jsonPath("$.employmentDetail").doesNotExist());
	}

	@Test
	void 기타인데_직접_입력이_없거나_길면_400() throws Exception {
		Cookie org = signupOrg("etc-org-b@lftall.gg", "Etc Bravo");

		for (String detail : new String[] { "null", "\"  \"", "\"" + "가".repeat(201) + "\"" }) {
			mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
					.content(form("기타", detail)))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		}
		// 200자는 됨
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("기타", "\"" + "가".repeat(200) + "\"")))
				.andExpect(status().isCreated());

		// 목록의 모르는 고용 형태 → 400
		mvc.perform(get("/api/postings?type=인턴"))
				.andExpect(status().isBadRequest());
	}

	// ─────────── 도우미 ───────────

	private static String form(String type, String detail) {
		return """
				{"title":"Etc 영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "employmentType":"%s","employmentDetail":%s,"region":"한국","always":true,"discord":"etc#0001",
				 "blocks":[]}""".formatted(type, detail);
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

}
