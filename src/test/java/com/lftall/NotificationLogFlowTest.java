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
import com.lftall.notification.DeliveryService;

import jakarta.servlet.http.Cookie;

// #179 관리자 알림 발송 기록: 지원 → 구단에 사이트 알림 · DM · 이메일 (안 보낸 이유 포함) → 지원서별 · 회원별 · 전체 조회
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class NotificationLogFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	DeliveryService deliveries;

	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'Nlog%')");
	}

	@Test
	void 지원하면_구단_알림_결과와_안_보낸_이유가_남음() throws Exception {
		Cookie orgA = signupOrg("nlog-org-a@lftall.gg", "Nlog Alpha");
		Cookie orgB = signupOrg("nlog-org-b@lftall.gg", "Nlog Bravo");
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', '300000000000077101', 'nlog_a' FROM users WHERE email = 'nlog-org-a@lftall.gg'""");
		Cookie player = signupPlayer("nlog-player@lftall.gg", "NlogPlayer");
		completeProfile(player);
		String appA = apply(player, createPosting(orgA));
		String appB = apply(player, createPosting(orgB));
		// 구단 B 가 이메일 스위치를 끈 뒤 지원 (구단 이메일 기본 켜짐, #181)
		mvc.perform(patch("/api/me/settings/alerts").cookie(orgB).contentType(MediaType.APPLICATION_JSON)
				.content("{\"alertId\":\"POSTING\",\"channel\":\"email\",\"on\":false}"))
				.andExpect(status().isNoContent());
		String appB2 = apply(player, createPosting(orgB));
		String orgAId = jdbc.queryForObject("SELECT id::text FROM users WHERE email = 'nlog-org-a@lftall.gg'",
				String.class);
		Cookie admin = admin("nlog-admin@lftall.gg");

		// 보내기 전: DM 은 보내는 중
		mvc.perform(get("/api/admin/applications/" + appA + "/notification-logs").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].dm.status").value("PENDING"));
		deliveries.sendDue();

		// 지원서별: A = 디스코드 연결 → DM 보냄, 이메일은 스위치 꺼짐
		mvc.perform(get("/api/admin/applications/" + appA + "/notification-logs").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].kind").value("POSTING"))
				.andExpect(jsonPath("$[0].title").value("「Nlog 영입」에 새 지원자가 있어요"))
				.andExpect(jsonPath("$[0].read").value(false))
				.andExpect(jsonPath("$[0].member.memberId").value(orgAId))
				.andExpect(jsonPath("$[0].member.role").value("ORG"))
				.andExpect(jsonPath("$[0].member.name").value("Nlog Alpha"))
				.andExpect(jsonPath("$[0].member.email").value("nlog-org-a@lftall.gg"))
				.andExpect(jsonPath("$[0].dm.status").value("SENT"))
				.andExpect(jsonPath("$[0].dm.attempts").value(1))
				.andExpect(jsonPath("$[0].dm.sentAt").exists())
				.andExpect(jsonPath("$[0].dm.reason").doesNotExist())
				.andExpect(jsonPath("$[0].dm.to").doesNotExist())
				.andExpect(jsonPath("$[0].email.status").value("SENT"))
				.andExpect(jsonPath("$[0].email.to").value("nlog-org-a@lftall.gg"));
		// B = 디스코드 미연결 · 이메일 기본 켜짐 → 보냄
		mvc.perform(get("/api/admin/applications/" + appB + "/notification-logs").cookie(admin))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].dm.status").value("SKIPPED"))
				.andExpect(jsonPath("$[0].dm.reason").value("NO_DISCORD"))
				.andExpect(jsonPath("$[0].email.status").value("SENT"))
				.andExpect(jsonPath("$[0].email.to").value("nlog-org-b@lftall.gg"));
		// B 이메일 끈 뒤 = 안 보냄 (스위치 꺼짐)
		mvc.perform(get("/api/admin/applications/" + appB2 + "/notification-logs").cookie(admin))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].dm.reason").value("NO_DISCORD"))
				.andExpect(jsonPath("$[0].email.status").value("SKIPPED"))
				.andExpect(jsonPath("$[0].email.reason").value("SWITCH_OFF"));

		// 회원별 · 전체 (검색 · 채널 · 결과 · 종류)
		mvc.perform(get("/api/admin/members/" + orgAId + "/notification-logs").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].dm.status").value("SENT"));
		mvc.perform(get("/api/admin/notification-logs").param("q", "nlog bravo").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].email.status").value("SKIPPED"));
		mvc.perform(get("/api/admin/notification-logs").param("q", "Nlog").param("channel", "EMAIL")
				.param("result", "SKIPPED").cookie(admin))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].member.name").value("Nlog Bravo"));
		mvc.perform(get("/api/admin/notification-logs").param("q", "Nlog").param("result", "SENT").param("kind",
				"POSTING").cookie(admin))
				.andExpect(jsonPath("$.length()").value(2));
		mvc.perform(get("/api/admin/notification-logs").param("q", "Nlog").param("channel", "DM").param("result",
				"FAILED").cookie(admin))
				.andExpect(jsonPath("$.length()").value(0));

		// 틀린 값 400 · 없는 것 404 · 관리자 아님 404
		mvc.perform(get("/api/admin/notification-logs").param("result", "DONE").cookie(admin))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(get("/api/admin/notification-logs").param("channel", "SMS").cookie(admin))
				.andExpect(status().isBadRequest());
		mvc.perform(get("/api/admin/applications/00000000-0000-0000-0000-000000000000/notification-logs")
				.cookie(admin)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/members/nope/notification-logs").cookie(admin))
				.andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/notification-logs").cookie(orgA)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/applications/" + appA + "/notification-logs").cookie(player))
				.andExpect(status().isNotFound());
	}

	private String apply(Cookie player, String postingId) throws Exception {
		String body = mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hi\"}"))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.applicationId");
	}

	private Cookie admin(String email) throws Exception {
		Cookie c = signupPlayer(email, "NlogAdm");
		jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = ?", email);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, joined_at)
				SELECT id, '알림기록', email, 'OPERATOR', 'ACTIVE', now() FROM users WHERE email = ?""", email);
		return c;
	}

	private String createPosting(Cookie org) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"Nlog 영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"nlog#0001","blocks":[]}"""))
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
