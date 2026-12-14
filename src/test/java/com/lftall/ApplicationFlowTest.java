package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.lftall.posting.PostingCloseJob;

import jakarta.servlet.http.Cookie;

// 2단계-5 통합 테스트: 선수가 지원하면 구단 지원자 목록에 나옴 → 합격이면 notified, 같은 결과 다시는 null
// · 두 번 지원 · 마감 공고 · 구단 계정의 지원은 거절 · 자동 마감 작업
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ApplicationFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	PostingCloseJob closeJob;

	// 테스트끼리 DB 를 같이 씀 → 여기서 만든 공고는 지워서 PostingFlowTest 의 목록 개수에 안 섞이게 (지원도 같이 지워짐)
	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE '%Apply%')");
	}

	@Test
	void 지원_목록_상태_메모_취소() throws Exception {
		Cookie org = signupOrg("apply-org@lftall.gg", "Apply Esports");
		Cookie player = signupPlayer("apply-player@lftall.gg", "ApplyTank");
		completeProfile(player);
		String postingId = createPosting(org, "PLAYER");
		String base = "/api/postings/" + postingId + "/applications";
		String orgBase = "/api/org/postings/" + postingId + "/applications";

		// 지원 → 201 { applicationId, appliedAt(UTC ISO) }
		String body = mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"메인탱커 2년차입니다.\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.appliedAt").value(endsWith("Z")))
				.andReturn().getResponse().getContentAsString();
		String appId = JsonPath.read(body, "$.applicationId");

		// 내 지원 · 두 번 지원은 409
		mvc.perform(get(base + "/me").cookie(player))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.applicationId").value(appId))
				.andExpect(jsonPath("$.message").value("메인탱커 2년차입니다."))
				.andExpect(jsonPath("$.status").doesNotExist());
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_APPLIED"));

		// 디스코드 연결 → 구단 목록: 스냅샷(표시값) + 지금 연락처 · 상태 REVIEW · 알림 없음
		String userId = jdbc.queryForObject("SELECT id::text FROM users WHERE email = 'apply-player@lftall.gg'",
				String.class);
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				VALUES (?::uuid, 'DISCORD', 'd-apply-1', '@apply_tank')""", userId);
		mvc.perform(get(orgBase).cookie(org))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].applicationId").value(appId))
				.andExpect(jsonPath("$[0].nickname").value("ApplyTank"))
				.andExpect(jsonPath("$[0].gameTitle").value("오버워치 2"))
				.andExpect(jsonPath("$[0].position").value("탱커"))
				.andExpect(jsonPath("$[0].currentTier").value("마스터"))
				.andExpect(jsonPath("$[0].region").value("한국"))
				.andExpect(jsonPath("$[0].level").value("PRO"))
				.andExpect(jsonPath("$[0].email").value("apply-player@lftall.gg"))
				.andExpect(jsonPath("$[0].discord").value("@apply_tank"))
				.andExpect(jsonPath("$[0].status").value("REVIEW"))
				.andExpect(jsonPath("$[0].memo").doesNotExist())
				.andExpect(jsonPath("$[0].notices.length()").value(0));

		// 상태: 합격 → notified · 같은 합격 → null · 보류 → null · 불합격(뒤집힘) → notified
		mvc.perform(setStatus(org, orgBase + "/" + appId, "PASS"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.notified.kind").value("PASS"))
				.andExpect(jsonPath("$.notified.at").exists());
		mvc.perform(setStatus(org, orgBase + "/" + appId, "PASS"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.notified").isEmpty());
		mvc.perform(setStatus(org, orgBase + "/" + appId, "HOLD")).andExpect(jsonPath("$.notified").isEmpty());
		mvc.perform(setStatus(org, orgBase + "/" + appId, "FAIL")).andExpect(jsonPath("$.notified.kind").value("FAIL"));
		assertThat(mvc.perform(setStatus(org, orgBase + "/" + appId, "FAIL")).andReturn().getResponse()
				.getContentAsString()).isEqualTo("{\"notified\":null}");

		// 메모: 저장 → 목록에 보임 · 빈 값이면 지움
		mvc.perform(put(orgBase + "/" + appId + "/memo").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("{\"memo\":\"트라이아웃 10/12 확정\"}"))
				.andExpect(status().isNoContent());
		mvc.perform(get(orgBase).cookie(org))
				.andExpect(jsonPath("$[0].status").value("FAIL"))
				.andExpect(jsonPath("$[0].memo").value("트라이아웃 10/12 확정"))
				.andExpect(jsonPath("$[0].notices.length()").value(2))
				.andExpect(jsonPath("$[0].notices[0].kind").value("PASS"))
				.andExpect(jsonPath("$[0].notices[1].kind").value("FAIL"));
		mvc.perform(put(orgBase + "/" + appId + "/memo").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("{\"memo\":\"  \"}"))
				.andExpect(status().isNoContent());
		mvc.perform(get(orgBase).cookie(org)).andExpect(jsonPath("$[0].memo").doesNotExist());

		// 취소 → 구단 목록에서 빠짐 · 내 지원 404 · 다시 지원 가능
		mvc.perform(delete(base + "/me").cookie(player)).andExpect(status().isNoContent());
		mvc.perform(get(orgBase).cookie(org)).andExpect(jsonPath("$.length()").value(0));
		mvc.perform(get(base + "/me").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(delete(base + "/me").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(setStatus(org, orgBase + "/" + appId, "PASS")).andExpect(status().isNotFound());
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isCreated());
		mvc.perform(get(orgBase).cookie(org))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].status").value("REVIEW"));
	}

	@Test
	void 내_공고_목록의_지원자_수와_새_지원() throws Exception {
		Cookie org = signupOrg("apply-org-c@lftall.gg", "Count Apply");
		Cookie player = signupPlayer("apply-player-c@lftall.gg", "ApplyCount");
		completeProfile(player);
		String postingId = createPosting(org, "PLAYER");
		String base = "/api/postings/" + postingId + "/applications";
		String item = "$[?(@.postingId == '" + postingId + "')]";

		// 지원 없음 → 0 · false (내 공고 목록에서만)
		mvc.perform(get("/api/orgs/me/postings").cookie(org))
				.andExpect(status().isOk())
				.andExpect(jsonPath(item + ".applicantCount").value(0))
				.andExpect(jsonPath(item + ".hasNewApplicants").value(false));
		mvc.perform(get("/api/postings/" + postingId)).andExpect(jsonPath("$.applicantCount").doesNotExist());

		// 지원 → 1 · true
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isCreated());
		mvc.perform(get("/api/orgs/me/postings").cookie(org))
				.andExpect(jsonPath(item + ".applicantCount").value(1))
				.andExpect(jsonPath(item + ".hasNewApplicants").value(true));

		// 24시간 지난 지원 → 수는 그대로 · 새 지원 아님
		jdbc.update("UPDATE applications SET applied_at = now() - interval '25 hours' WHERE posting_id = ?::uuid",
				postingId);
		mvc.perform(get("/api/orgs/me/postings").cookie(org))
				.andExpect(jsonPath(item + ".applicantCount").value(1))
				.andExpect(jsonPath(item + ".hasNewApplicants").value(false));

		// 취소 → 0 · 비로그인 → 401
		mvc.perform(delete(base + "/me").cookie(player)).andExpect(status().isNoContent());
		mvc.perform(get("/api/orgs/me/postings").cookie(org))
				.andExpect(jsonPath(item + ".applicantCount").value(0))
				.andExpect(jsonPath(item + ".hasNewApplicants").value(false));
		mvc.perform(get("/api/orgs/me/postings")).andExpect(status().isUnauthorized());
	}

	@Test
	void 구단_계정_미완성_프로필_마감_공고_남의_공고는_거절() throws Exception {
		Cookie org = signupOrg("apply-org-a@lftall.gg", "Alpha Apply");
		Cookie other = signupOrg("apply-org-b@lftall.gg", "Bravo Apply");
		Cookie player = signupPlayer("apply-player-b@lftall.gg", "ApplyHeal");
		String postingId = createPosting(org, "PLAYER");
		String base = "/api/postings/" + postingId + "/applications";
		String orgBase = "/api/org/postings/" + postingId + "/applications";

		// 구단 계정 → 403 NOT_PLAYER · 비로그인 → 401
		mvc.perform(post(base).cookie(other).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_PLAYER"));
		mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isUnauthorized());
		mvc.perform(get(base + "/me")).andExpect(status().isUnauthorized());

		// 프로필 안 채움 → 400 PROFILE_INCOMPLETE · 스태프 역할 없이 스태프 공고 → 같음
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("PROFILE_INCOMPLETE"));
		completeProfile(player);
		String staffPosting = createPosting(org, "STAFF");
		mvc.perform(post("/api/postings/" + staffPosting + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(jsonPath("$.code").value("PROFILE_INCOMPLETE"));

		// 없는 공고 → 404 · 남의 공고 지원자 목록 · 상태 → 403 NOT_POSTING_OWNER · 선수도 403
		mvc.perform(post("/api/postings/" + UUID.randomUUID() + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isNotFound());
		String appId = JsonPath.read(mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"\"}")).andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.applicationId");
		mvc.perform(get(orgBase).cookie(other))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_POSTING_OWNER"));
		mvc.perform(get(orgBase).cookie(player)).andExpect(status().isForbidden());
		mvc.perform(setStatus(other, orgBase + "/" + appId, "PASS")).andExpect(status().isForbidden());

		// 잘못된 상태 · 300자 넘는 메모 → 400 · 다른 공고의 지원 id → 404
		mvc.perform(setStatus(org, orgBase + "/" + appId, "DONE"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(put(orgBase + "/" + appId + "/memo").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("{\"memo\":\"" + "a".repeat(301) + "\"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(setStatus(org, "/api/org/postings/" + staffPosting + "/applications/" + appId, "PASS"))
				.andExpect(status().isNotFound());

		// 마감한 공고 → 400 POSTING_CLOSED (취소한 뒤 다시 지원해도)
		mvc.perform(delete(base + "/me").cookie(player)).andExpect(status().isNoContent());
		mvc.perform(patch("/api/postings/" + postingId + "/close").cookie(org)).andExpect(status().isNoContent());
		mvc.perform(post(base).cookie(player).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("POSTING_CLOSED"));

		// 자동 마감 작업: 마감일 자정이 지난 OPEN 공고 → DB 값도 CLOSED
		jdbc.update("""
				UPDATE postings SET deadline = current_date - 2, deadline_tz = 'Asia/Seoul', closes_at = now() - interval '1 day'
				WHERE id = ?::uuid""", staffPosting);
		closeJob.run();
		assertThat(jdbc.queryForObject("SELECT status FROM postings WHERE id = ?::uuid", String.class, staffPosting))
				.isEqualTo("CLOSED");
	}

	// ─────────── 도우미 ───────────

	private RequestBuilder setStatus(Cookie who, String url, String value) {
		return patch(url).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"" + value + "\"}");
	}

	private String createPosting(Cookie org, String kind) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"영입","level":"PRO","game":"오버워치 2","kind":"%s","position":"탱커","tier":"all",
				 "career":"무관","employmentType":"정규","region":"한국","always":true,
				 "discord":"apply#0001","blocks":[]}""".formatted(kind)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
	}

	private void completeProfile(Cookie player) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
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
