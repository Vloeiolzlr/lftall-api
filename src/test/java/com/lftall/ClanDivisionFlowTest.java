package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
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

// 6-10 통합 테스트: 인증 클랜 클랜장이 게임 팀 추가 신청 → 심사 중 팀은 프로필에 안 보임 · 관리자 목록 ADD_TEAM(기존 팀 existing) →
// 승인하면 프로필에 보임 / 반려하면 대기 팀 지우고 다시 신청 가능 · 클랜장 아님 403 · 대기 심사 · 이미 있는 게임 · 다른 클랜 409
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanDivisionFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 팀_추가_신청_심사_뒤_보임() throws Exception {
		Cookie admin = operator("division-op1@lftall.gg", "하늘");
		Cookie leader = leader("division-leader1@lftall.gg", "DivLead");
		String clanId = approvedClan(admin, leader, "Div One", "DIV", "1300000000000000201");

		// 신청 → 204 · 대기 팀(PENDING) + 클랜장 명단 · 심사 ADD_TEAM
		add(leader, clanId, "VAL", "ASIA").andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT status FROM clan_teams WHERE clan_id = ?::uuid AND game = 'VAL'",
				String.class, clanId)).isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_team_members WHERE clan_id = ?::uuid AND game = 'VAL'",
				Integer.class, clanId)).isOne();

		// 심사 중 팀은 프로필 · 관리 화면에 안 보임
		mvc.perform(get("/api/clans/" + clanId)).andExpect(jsonPath("$.divisions.length()").value(1));
		mvc.perform(get("/api/clans/me/manage").cookie(leader)).andExpect(status().isOk());

		// 관리자 목록: 기존 팀은 existing, 새 팀은 클랜장 1명
		String list = mvc.perform(get("/api/admin/clans").param("status", "PENDING").cookie(admin))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> mine = JsonPath.read(list, "$[?(@.clanId == '" + clanId + "')]");
		assertThat(mine).hasSize(1);
		Map<String, Object> c = mine.getFirst();
		assertThat(c).containsEntry("kind", "ADD_TEAM").containsEntry("status", "PENDING");
		assertThat((String) JsonPath.read(c, "$.teams[0].game")).isEqualTo("오버워치 2");
		assertThat((Boolean) JsonPath.read(c, "$.teams[0].existing")).isTrue();
		assertThat((Integer) JsonPath.read(c, "$.teams[0].members")).isOne();
		assertThat((String) JsonPath.read(c, "$.teams[1].game")).isEqualTo("발로란트");
		assertThat((String) JsonPath.read(c, "$.teams[1].server")).isEqualTo("ASIA");
		assertThat((String) JsonPath.read(c, "$.teams[1].lead")).isEqualTo("DivLead");
		assertThat((List<?>) JsonPath.read(c, "$.teams[1].roster")).hasSize(1);
		assertThat((String) JsonPath.read(c, "$.discord.serverId")).isEqualTo("1300000000000000201");

		// 대기 심사가 있으면 다른 게임도 409
		add(leader, clanId, "LOL", "KR").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CLAN_REVIEW_PENDING"));

		// 승인 → 운영 · 프로필에 2팀 · 같은 게임 다시 409
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(admin)).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId))
				.andExpect(jsonPath("$.divisions.length()").value(2))
				.andExpect(jsonPath("$.divisions[1].game").value("발로란트"))
				.andExpect(jsonPath("$.divisions[1].league").value("배치 중"));
		add(leader, clanId, "VAL", "KR").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("TEAM_EXISTS"));
	}

	@Test
	void 반려하면_다시_신청_클랜장_아니면_403() throws Exception {
		Cookie admin = operator("division-op2@lftall.gg", "바다");
		Cookie leader = leader("division-leader2@lftall.gg", "DivLeadTwo");
		String clanId = approvedClan(admin, leader, "Div Two", "DIVT", "1300000000000000202");
		Cookie other = leader("division-other2@lftall.gg", "DivOther");

		// 비로그인 401 · 클랜장 아님 403 · 없는 클랜 404 · 잘못된 서버 · 게임 400
		add(null, clanId, "VAL", "KR").andExpect(status().isUnauthorized());
		add(other, clanId, "VAL", "KR").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_LEADER"));
		add(leader, UUID.randomUUID().toString(), "VAL", "KR").andExpect(status().isNotFound());
		add(leader, clanId, "VAL", "EU").andExpect(status().isBadRequest());
		add(leader, clanId, "XX", "KR").andExpect(status().isBadRequest());

		// 반려 → 대기 팀 · 명단 지움, 클랜은 인증 그대로 → 바로 다시 신청 가능
		add(leader, clanId, "VAL", "KR").andExpect(status().isNoContent());
		mvc.perform(post("/api/admin/clans/" + clanId + "/reject").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"reasons":["팀 인원 부족"],"message":"팀원을 더 모아 주세요.","allowResubmit":true}"""))
				.andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_teams WHERE clan_id = ?::uuid", Integer.class, clanId))
				.isOne();
		assertThat(jdbc.queryForObject("SELECT status FROM clans WHERE id = ?::uuid", String.class, clanId))
				.isEqualTo("APPROVED");
		add(leader, clanId, "VAL", "KR").andExpect(status().isNoContent());

		// 클랜장이 그 게임에서 이미 다른 클랜 팀에 있으면 409 (other 를 위 클랜의 VAL 명단에 넣음)
		String otherClan = approvedClan(admin, other, "Div Other", "DIVO", "1300000000000000203");
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id, role)
				SELECT ?::uuid, id, 'MEMBER' FROM users WHERE email = 'division-other2@lftall.gg'""", clanId);
		jdbc.update("""
				INSERT INTO clan_team_members (team_id, clan_id, game, user_id, position, tier)
				SELECT t.id, t.clan_id, t.game, u.id, '', '' FROM clan_teams t, users u
				 WHERE t.clan_id = ?::uuid AND t.game = 'VAL' AND u.email = 'division-other2@lftall.gg'""", clanId);
		add(other, otherClan, "VAL", "KR").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_IN_CLAN_GAME"));
		add(other, otherClan, "OW2", "KR").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("TEAM_EXISTS"));
		add(other, otherClan, "LOL", "NA").andExpect(status().isNoContent());
	}

	private ResultActions add(Cookie who, String clanId, String game, String server) throws Exception {
		var req = post("/api/clans/" + clanId + "/divisions").contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"%s\",\"server\":\"%s\"}".formatted(game, server));
		return mvc.perform(who == null ? req : req.cookie(who));
	}

	/** 클랜 등록(OW2 팀) → 관리자 승인 → clanId */
	private String approvedClan(Cookie admin, Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(create(leader, name, tag, serverId).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(admin)).andExpect(status().isNoContent());
		return clanId;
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
