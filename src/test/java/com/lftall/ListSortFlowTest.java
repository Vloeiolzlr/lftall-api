package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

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

// #156 목록 정렬 ?sort=latest|popular (선수 · 공고 · 클랜 모집 · 대회) + 대회 조회수
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ListSortFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// 다른 테스트의 목록 개수 · 순서에 안 섞이게
	@AfterEach
	void 정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'SortOrg%')");
		jdbc.update("DELETE FROM tournaments WHERE title LIKE 'SortCup%'");
	}

	@Test
	void 공고_기본은_마감순_최신순_인기순() throws Exception {
		Cookie org = signup("sort-org@lftall.gg", "\"role\":\"ORG\",\"orgName\":\"SortOrg A\",\"gameTitles\":[\"OW2\"]");
		String older = posting(org, "SortOrg 1", "\"deadline\":\"" + LocalDate.now().plusDays(3) + "\"");
		String newer = posting(org, "SortOrg 2", "\"always\":true");
		jdbc.update("UPDATE postings SET created_at = now() - interval '1 day' WHERE id = ?::uuid", older);
		jdbc.update("UPDATE postings SET views = 50 WHERE id = ?::uuid", older);

		// 기본 = 마감 임박순 (상시는 뒤), latest = 최근 등록순, popular = 조회수순
		mvc.perform(get("/api/postings?q=SortOrg"))
				.andExpect(jsonPath("$.content[0].postingId").value(older));
		mvc.perform(get("/api/postings?q=SortOrg&sort=latest"))
				.andExpect(jsonPath("$.content[0].postingId").value(newer));
		mvc.perform(get("/api/postings?q=SortOrg&sort=popular"))
				.andExpect(jsonPath("$.content[0].postingId").value(older));
		jdbc.update("UPDATE postings SET views = 100 WHERE id = ?::uuid", newer);
		mvc.perform(get("/api/postings?q=SortOrg&sort=POPULAR"))
				.andExpect(jsonPath("$.content[0].postingId").value(newer));
	}

	@Test
	void 모르는_sort_는_400() throws Exception {
		for (String url : new String[] { "/api/players?sort=views", "/api/postings?sort=views",
				"/api/recruits?sort=views", "/api/tournaments?sort=views" }) {
			mvc.perform(get(url))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		}
		for (String url : new String[] { "/api/players?sort=popular", "/api/recruits?sort=latest",
				"/api/tournaments?sort=latest" }) {
			mvc.perform(get(url)).andExpect(status().isOk());
		}
	}

	@Test
	void 대회_조회수는_남이_열면_오르고_수정_시각은_그대로() throws Exception {
		Cookie host = signup("sort-host@lftall.gg", "\"role\":\"HOST\",\"hostName\":\"Sort Host\"");
		Cookie viewer = signup("sort-viewer@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"SortViewer\"");
		String id = JsonPath.read(mvc.perform(post("/api/tournaments").cookie(host)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"title":"SortCup","game":"OW2","hostName":"주최팀","sourceUrl":"https://sort.example/cup",
						 "signupEndsAt":"%s","body":"<p>안내</p>"}""".formatted(day(7))))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.id");

		// 승인 전엔 조회수 안 셈 (등록자만 봄)
		mvc.perform(get("/api/tournaments/" + id).cookie(host)).andExpect(status().isOk());
		jdbc.update("UPDATE tournaments SET status = 'APPROVED' WHERE id = ?::uuid", id);
		Instant updated = jdbc.queryForObject("SELECT updated_at FROM tournaments WHERE id = ?::uuid", Instant.class, id);

		mvc.perform(get("/api/tournaments/" + id)).andExpect(status().isOk());
		mvc.perform(get("/api/tournaments/" + id).cookie(viewer)).andExpect(status().isOk());
		mvc.perform(get("/api/tournaments/" + id).cookie(host)).andExpect(status().isOk()); // 본인은 안 셈
		assertThat(jdbc.queryForObject("SELECT views FROM tournaments WHERE id = ?::uuid", Long.class, id)).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT updated_at FROM tournaments WHERE id = ?::uuid", Instant.class, id))
				.isEqualTo(updated);

		// 인기순이면 맨 앞 (모집 중 글 중 조회수 가장 많게)
		jdbc.update("UPDATE tournaments SET views = 1000000 WHERE id = ?::uuid", id);
		mvc.perform(get("/api/tournaments?sort=popular"))
				.andExpect(jsonPath("$.content[0].id").value(id));
	}

	// ─────────── 도우미 ───────────

	private static String day(int n) {
		return Instant.now().plus(Duration.ofDays(n)).toString();
	}

	private String posting(Cookie org, String title, String when) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
						 "employmentType":"정규","region":"한국",%s,"discord":"sort#0001","blocks":[]}"""
						.formatted(title, when)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");
	}

	private Cookie signup(String email, String fields) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23",%s,"agreedToTerms":true}
				""".formatted(email, fields)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
		TestOrgs.ready(jdbc, email);
		return c;
	}

}
