package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;

import jakarta.servlet.http.Cookie;

// 6-2 통합 테스트: 클랜 신청 → 관리자 목록(디스코드 · 비슷한 이름) → 승인(인증 · 레이팅 1,000 · 알림 DM/이메일 · 처리 기록) ·
// 팀 추가 승인 / 반려(재신청 불가 → 같은 서버 막힘, 다른 서버는 바로 다시 신청) · 비관리자 404 · 이미 처리 409
// 가짜 디스코드 확인: 서버 id 끝이 000 · 999 가 아니면 통과
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanReviewFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 클랜_신청_목록_승인_팀_추가() throws Exception {
		Cookie admin = operator("review-op1@lftall.gg", "민지");
		Cookie leader = leader("review-leader1@lftall.gg", "NovaLead");
		// 이름이 같은 인증 구단 → 비슷한 이름에 나옴
		Cookie org = signup("review-org1@lftall.gg", "ORG", "\"orgName\":\"NOVA Esports\",\"gameTitles\":[\"VAL\"]");
		jdbc.update("UPDATE orgs SET verified = true, verified_at = now() WHERE name = 'NOVA Esports'");
		String clanId = create(leader, "Nova Esports", "NOVA", "1300000000000000101").andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		clanId = JsonPath.read(clanId, "$.clanId");

		// 대기 목록: 시간은 ISO, age → createdAt, msgs7d → recentActivity
		String list = mvc.perform(get("/api/admin/clans").param("status", "PENDING").cookie(admin))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> mine = JsonPath.read(list, "$[?(@.clanId == '" + clanId + "')]");
		assertThat(mine).hasSize(1);
		Map<String, Object> c = mine.getFirst();
		assertThat(c).containsEntry("tag", "NOVA").containsEntry("kind", "NEW").containsEntry("status", "PENDING")
				.containsEntry("intro", "Nova clan").containsEntry("applicant", "NovaLead · review-leader1@lftall.gg")
				.doesNotContainKey("decidedAt").doesNotContainKey("decision");
		assertThat(Instant.parse((String) c.get("submittedAt"))).isBefore(Instant.now().plusSeconds(1));
		assertThat((String) JsonPath.read(c, "$.teams[0].game")).isEqualTo("오버워치 2");
		assertThat((String) JsonPath.read(c, "$.teams[0].lead")).isEqualTo("NovaLead");
		assertThat((String) JsonPath.read(c, "$.discord.serverId")).isEqualTo("1300000000000000101");
		assertThat((String) JsonPath.read(c, "$.discord.inviter")).isEqualTo("NovaLead (관리자)");
		assertThat((Boolean) JsonPath.read(c, "$.discord.recentActivity")).isTrue();
		assertThat((Boolean) JsonPath.read(c, "$.discord.isNew")).isNotNull();
		assertThat((String) JsonPath.read(c, "$.discord.createdAt")).endsWith("Z");
		assertThat((String) JsonPath.read(c, "$.discord.checkedAt")).isEqualTo(c.get("submittedAt"));
		assertThat((Map<String, Object>) c.get("discord")).doesNotContainKeys("age", "msgs7d");
		assertThat((List<String>) c.get("similar")).contains("NOVA Esports (아마추어 구단 · 인증)");

		// 승인 → 인증 클랜 · 팀 운영 · 레이팅 1,000 · 배치 중, 클랜 찾기에 나옴
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"활동 기록 양호\"}"))
				.andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT status FROM clans WHERE id = ?::uuid", String.class, clanId))
				.isEqualTo("APPROVED");
		assertThat(jdbc.queryForMap("SELECT status, rating, league FROM clan_teams WHERE clan_id = ?::uuid", UUID.fromString(clanId)))
				.containsEntry("status", "ACTIVE").containsEntry("rating", 1000).containsEntry("league", null);
		mvc.perform(get("/api/clans")).andExpect(jsonPath("$[?(@.clanId == '" + clanId + "')]").isNotEmpty());

		// 클랜장 알림 (NOTICE) + 스위치와 상관없이 이메일 (디스코드 미연결이라 DM 대신)
		mvc.perform(get("/api/notifications").cookie(leader))
				.andExpect(jsonPath("$[0].kind").value("NOTICE"))
				.andExpect(jsonPath("$[0].title").value("[NOVA] Nova Esports 클랜 신청이 승인됐어요"))
				.andExpect(jsonPath("$[0].href").value("/clans/" + clanId));
		assertThat(jdbc.queryForList("""
				SELECT d.channel FROM notification_deliveries d JOIN users u ON u.id = d.user_id
				WHERE u.email = 'review-leader1@lftall.gg' AND d.status <> 'SKIPPED'""", String.class)).containsExactly("EMAIL");

		// 처리 기록 · 목록의 decision · 다시 누르면 409
		Map<String, Object> log = jdbc.queryForMap("""
				SELECT actor_name, action, category, tone, target_label, note, link FROM audit_log WHERE target_id = ?""",
				clanId);
		assertThat(log).containsEntry("actor_name", "운영자 민지").containsEntry("action", "승인")
				.containsEntry("category", "REVIEW").containsEntry("tone", "approve")
				.containsEntry("target_label", "클랜 · [NOVA] Nova Esports").containsEntry("note", "활동 기록 양호")
				.containsEntry("link", null);
		mvc.perform(get("/api/admin/clans").param("status", "APPROVED").cookie(admin))
				.andExpect(jsonPath("$[?(@.clanId == '" + clanId + "')].decision").value("운영자 민지 · 활동 기록 양호"))
				.andExpect(jsonPath("$[?(@.clanId == '" + clanId + "')].decidedAt").value(contains(endsWith("Z"))));
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(admin))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_DECIDED"));

		// 팀 추가 신청 (신청 API 는 뒤 단계 — 지금은 SQL) → 승인하면 새 팀만 운영, 클랜은 그대로
		jdbc.update("""
				INSERT INTO clan_teams (clan_id, game, server, lead_user_id)
				SELECT id, 'VAL', 'KR', leader_user_id FROM clans WHERE id = ?::uuid""", clanId);
		jdbc.update("""
				INSERT INTO clan_reviews (clan_id, kind, teams, discord_check, applicant_user_id)
				SELECT clan_id, 'ADD_TEAM', '[]', discord_check, applicant_user_id FROM clan_reviews
				 WHERE clan_id = ?::uuid""", clanId);
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(admin)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForList("SELECT status FROM clan_teams WHERE clan_id = ?::uuid", String.class, clanId))
				.containsExactly("ACTIVE", "ACTIVE");
		mvc.perform(get("/api/notifications").cookie(leader))
				.andExpect(jsonPath("$[0].title").value("[NOVA] Nova Esports 게임 팀 추가 신청이 승인됐어요"));
	}

	@Test
	void 반려하면_같은_서버는_막히고_비관리자는_404() throws Exception {
		Cookie admin = operator("review-op2@lftall.gg", "서연");
		Cookie leader = leader("review-leader2@lftall.gg", "GgLead");
		String clanId = JsonPath.read(create(leader, "GG", "GGR", "1300000000000000102").andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.clanId");

		// 비로그인 · 선수 → 404 · 없는 클랜 404 · 잘못된 status 400 · 사유 없음 400
		mvc.perform(get("/api/admin/clans")).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/clans").cookie(leader)).andExpect(status().isNotFound());
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(leader)).andExpect(status().isNotFound());
		mvc.perform(post("/api/admin/clans/" + UUID.randomUUID() + "/approve").cookie(admin))
				.andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/clans").param("status", "DONE").cookie(admin)).andExpect(status().isBadRequest());
		mvc.perform(post("/api/admin/clans/" + clanId + "/reject").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"reasons\":[],\"message\":\"x\",\"allowResubmit\":true}"))
				.andExpect(status().isBadRequest());

		// 반려 (재신청 불가) → REJECTED · 명단 지움 · 안내문 그대로 · 처리 기록
		mvc.perform(post("/api/admin/clans/" + clanId + "/reject").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"reasons":["서버 활동 부족"],"message":"같은 디스코드 서버로는 다시 신청할 수 없습니다.","allowResubmit":false}"""))
				.andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT status FROM clans WHERE id = ?::uuid", String.class, clanId))
				.isEqualTo("REJECTED");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_members WHERE clan_id = ?::uuid", Integer.class, clanId))
				.isZero();
		mvc.perform(get("/api/notifications").cookie(leader))
				.andExpect(jsonPath("$[0].title").value("[GGR] GG 클랜 신청이 반려됐어요"))
				.andExpect(jsonPath("$[0].body").value("같은 디스코드 서버로는 다시 신청할 수 없습니다."));
		assertThat(jdbc.queryForObject("SELECT tone FROM audit_log WHERE target_id = ?", String.class, clanId))
				.isEqualTo("reject");
		mvc.perform(get("/api/admin/clans").param("status", "REJECTED").cookie(admin))
				.andExpect(jsonPath("$[?(@.clanId == '" + clanId + "')].decision").value("운영자 서연 · 서버 활동 부족 · 재신청 불가"));
		mvc.perform(post("/api/admin/clans/" + clanId + "/reject").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"reasons":["기타"],"message":"x","allowResubmit":true}"""))
				.andExpect(status().isConflict());

		// 같은 서버로 다시 → 막힘. 다른 서버 · 같은 태그면 바로 다시 신청 가능
		create(leader, "GG", "GGR", "1300000000000000102").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DISCORD_SERVER_BLOCKED"));
		create(leader, "GG", "GGR", "1300000000000000103").andExpect(status().isOk());
	}

	// ─────────── 도우미 ───────────

	/** 2단계 인증을 등록한 운영자를 넣고 로그인 → 관리자 세션 쿠키 */
	private Cookie operator(String email, String name) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, 'OPERATOR', 'ACTIVE', ?, now())""", userId, name, email, totp.encrypt(secret));
		String challenge = JsonPath.read(mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.challenge");
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	/** 프로필까지 채운 선수 (클랜 등록 조건) */
	private Cookie leader(String email, String nickname) throws Exception {
		Cookie c = signup(email, "PLAYER", "\"nickname\":\"" + nickname + "\"");
		mvc.perform(patch("/api/players/me").cookie(c).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
		return c;
	}

	private ResultActions create(Cookie who, String name, String tag, String serverId) throws Exception {
		return mvc.perform(post("/api/clans").cookie(who).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"}],"intro":"Nova clan","discordServerId":"%s"}
				""".formatted(name, tag, serverId)));
	}

	private Cookie signup(String email, String role, String extra) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"%s",%s,"agreedToTerms":true}
				""".formatted(email, role, extra)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
