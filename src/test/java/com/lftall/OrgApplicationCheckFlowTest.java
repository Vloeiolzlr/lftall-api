package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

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
import com.lftall.application.ApplicationReminderJob;

import jakarta.servlet.http.Cookie;

// #181 구단 지원 확인: 이메일 기본 켜짐 · 지원자 화면 열면 확인 시각 + 알림 읽음 · 7일 검토 안 한 지원 알림
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrgApplicationCheckFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	ApplicationReminderJob reminder;

	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'Ocheck%')");
	}

	@Test
	void 구단_이메일_기본_켜짐() throws Exception {
		Cookie org = signupOrg("ocheck-org-d@lftall.gg", "Ocheck Default");
		String body = mvc.perform(get("/api/me/settings").cookie(org)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		assertThat((Boolean) JsonPath.read(body, "$.alerts.POSTING.email")).isTrue();
		assertThat((Boolean) JsonPath.read(body, "$.alerts.POSTING.dm")).isTrue();
		assertThat((Boolean) JsonPath.read(body, "$.alerts.NOTICE.email")).isFalse();
		// 선수는 그대로 꺼짐
		Cookie player = signupPlayer("ocheck-player-d@lftall.gg", "OcheckDef");
		String pb = mvc.perform(get("/api/me/settings").cookie(player)).andReturn().getResponse().getContentAsString();
		assertThat((List<Boolean>) JsonPath.read(pb, "$.alerts.*.email")).containsOnly(false);
	}

	@Test
	void 지원자_화면을_열면_확인_시각과_알림_읽음() throws Exception {
		Cookie org = signupOrg("ocheck-org-v@lftall.gg", "Ocheck View");
		Cookie player = signupPlayer("ocheck-player-v@lftall.gg", "OcheckView");
		completeProfile(player);
		String postingId = createPosting(org);
		String appId = apply(player, postingId);
		Cookie admin = admin("ocheck-admin-v@lftall.gg");

		mvc.perform(get("/api/admin/applications/" + appId).cookie(admin))
				.andExpect(jsonPath("$.application.orgViewedAt").doesNotExist());
		assertThat(unread("ocheck-org-v@lftall.gg")).isEqualTo(1);

		mvc.perform(get("/api/org/postings/" + postingId + "/applications").cookie(org)).andExpect(status().isOk());
		String first = jdbc.queryForObject("SELECT org_viewed_at::text FROM applications WHERE id = ?::uuid",
				String.class, appId);
		mvc.perform(get("/api/admin/applications/" + appId).cookie(admin))
				.andExpect(jsonPath("$.application.orgViewedAt").exists());
		mvc.perform(get("/api/admin/applications").param("q", "Ocheck View").cookie(admin))
				.andExpect(jsonPath("$[0].orgViewedAt").exists());
		assertThat(unread("ocheck-org-v@lftall.gg")).isZero();

		// 다시 열어도 처음 시각 그대로
		mvc.perform(get("/api/org/postings/" + postingId + "/applications").cookie(org)).andExpect(status().isOk());
		assertThat(jdbc.queryForObject("SELECT org_viewed_at::text FROM applications WHERE id = ?::uuid",
				String.class, appId)).isEqualTo(first);
	}

	@Test
	void 일주일_검토_안_한_지원은_공고마다_한_번_알림() throws Exception {
		Cookie org = signupOrg("ocheck-org-r@lftall.gg", "Ocheck Remind");
		Cookie p1 = signupPlayer("ocheck-player-r1@lftall.gg", "OcheckR1");
		Cookie p2 = signupPlayer("ocheck-player-r2@lftall.gg", "OcheckR2");
		completeProfile(p1);
		completeProfile(p2);
		String open = createPosting(org);
		String closed = createPosting(org);
		String fresh = createPosting(org);
		String a1 = apply(p1, open);
		String a2 = apply(p2, open);
		String a3 = apply(p1, closed);
		apply(p2, fresh);
		String a5 = apply(p2, closed);
		// open 의 두 지원과 closed 의 두 지원은 8일 전, fresh 는 오늘. a2 는 이미 보류로 처리
		jdbc.update("UPDATE applications SET applied_at = now() - interval '8 days' WHERE id IN (?::uuid, ?::uuid, ?::uuid, ?::uuid)",
				a1, a2, a3, a5);
		mvc.perform(patch("/api/org/postings/" + open + "/applications/" + a2).cookie(org)
				.contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"HOLD\"}")).andExpect(status().isOk());
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() WHERE id = ?::uuid", closed);

		reminder.run();
		List<String> titles = jdbc.queryForList("""
				SELECT n.title FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = 'ocheck-org-r@lftall.gg' AND n.title LIKE '%일주일%'""", String.class);
		assertThat(titles).containsExactly("「Ocheck 영입」에 일주일 넘게 검토하지 않은 지원이 1건 있어요");
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = 'ocheck-org-r@lftall.gg' AND n.title LIKE '%일주일%'
				   AND n.href = ?""", Integer.class, "/me/org/postings/" + open + "/applicants")).isEqualTo(1);
		// 이메일도 쌓임 (구단 기본 켜짐)
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM notification_deliveries d JOIN notifications n ON n.id = d.notification_id
				 WHERE n.title LIKE '%일주일%' AND d.channel = 'EMAIL' AND d.status = 'PENDING'
				   AND d.user_id = (SELECT id FROM users WHERE email = 'ocheck-org-r@lftall.gg')""", Integer.class))
				.isEqualTo(1);

		// 다시 돌려도 더 안 보냄
		reminder.run();
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = 'ocheck-org-r@lftall.gg' AND n.title LIKE '%일주일%'""", Integer.class)).isEqualTo(1);
		// 선수에게는 안 감
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email LIKE 'ocheck-player-r%' AND n.title LIKE '%일주일%'""", Integer.class)).isZero();
	}

	private int unread(String email) {
		return jdbc.queryForObject("""
				SELECT count(*) FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = ? AND n.read_at IS NULL""", Integer.class, email);
	}

	private String apply(Cookie player, String postingId) throws Exception {
		String body = mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hi\"}"))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.applicationId");
	}

	private Cookie admin(String email) throws Exception {
		Cookie c = signupPlayer(email, "OcheckAdm");
		jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = ?", email);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, joined_at)
				SELECT id, '확인', email, 'OPERATOR', 'ACTIVE', now() FROM users WHERE email = ?""", email);
		return c;
	}

	private String createPosting(Cookie org) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"Ocheck 영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"ocheck#0001","blocks":[]}"""))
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
