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

// #100 통합 테스트: 관리자 회원 프로필 보기 · 수정 (선수 · 구단) — 사유 필수 · 사진은 지우기만 · 처리 기록 · 회원 알림 ·
// 바뀐 게 없으면 기록 안 남김 · 닉네임 중복 409 · 비관리자 404 · 탈퇴 대기 409
@SpringBootTest(properties = "lftall.test.db=member-profile")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberProfileFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 선수_프로필_수정() throws Exception {
		Cookie op = admin("mp-op@lftall.gg", "민지", "OPERATOR");
		Cookie player = signupPlayer("mp-p1@lftall.gg", "BadNick");
		signupPlayer("mp-p2@lftall.gg", "TakenNick");
		String id = userId("mp-p1@lftall.gg");
		jdbc.update("UPDATE player_profiles SET bio = '욕설 소개', avatar_url = 'http://localhost:9000/lftall-public/a.png' WHERE user_id = ?::uuid", id);

		// 보기: 본인이 보는 모양, 조회수 안 오름. 비관리자 · 본인 404, 없는 회원 404
		mvc.perform(get("/api/admin/members/" + id + "/profile").cookie(op)).andExpect(status().isOk())
				.andExpect(jsonPath("$.kind").value("PLAYER"))
				.andExpect(jsonPath("$.player.nickname").value("BadNick"))
				.andExpect(jsonPath("$.player.bio").value("욕설 소개"))
				.andExpect(jsonPath("$.org").doesNotExist());
		assertThat(jdbc.queryForObject("SELECT views FROM player_profiles WHERE user_id = ?::uuid", Integer.class, id)).isZero();
		mvc.perform(get("/api/admin/members/" + id + "/profile").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/members/" + UUID.randomUUID() + "/profile").cookie(op)).andExpect(status().isNotFound());

		// 사유 없음 400 · 선수인데 org 로 보냄 400 · 남의 닉네임 409 · 새 사진으로 바꾸기 400
		edit(op, id, "{\"player\":{\"bio\":\"x\"}}").andExpect(status().isBadRequest());
		edit(op, id, "{\"reason\":\"욕설\",\"org\":{\"name\":\"x\"}}").andExpect(status().isBadRequest());
		edit(op, id, "{\"reason\":\"욕설\",\"player\":{\"nickname\":\"TakenNick\"}}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NICKNAME_TAKEN"));
		edit(op, id, "{\"reason\":\"욕설\",\"player\":{\"avatarUrl\":\"http://localhost:9000/lftall-public/b.png\"}}")
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ADMIN_IMAGE_DELETE_ONLY"));
		assertThat(auditCount(id)).isZero();

		// 닉네임 · 소개 바꾸고 사진 지우기 (나머지 칸은 그대로)
		edit(op, id, """
				{"reason":"욕설 닉네임 · 소개","player":{"nickname":"CleanNick","bio":"","avatarUrl":null,"region":"한국"}}""")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.kind").value("PLAYER"))
				.andExpect(jsonPath("$.player.nickname").value("CleanNick"))
				.andExpect(jsonPath("$.player.bio").doesNotExist())
				.andExpect(jsonPath("$.player.avatarUrl").doesNotExist());
		mvc.perform(get("/api/players/me").cookie(player)).andExpect(jsonPath("$.nickname").value("CleanNick"));
		Map<String, Object> a = jdbc.queryForMap("SELECT action, actor_name, target_label, note, link FROM audit_log WHERE target_id = ?", id);
		assertThat(a).containsEntry("action", "프로필 수정").containsEntry("actor_name", "운영자 민지")
				.containsEntry("target_label", "회원 · CleanNick").containsEntry("link", "members");
		assertThat((String) a.get("note")).startsWith("욕설 닉네임 · 소개 — 바꾼 칸: ")
				.contains("nickname", "bio", "region", "avatarUrl").doesNotContain("views", "updatedAt");
		Map<String, Object> n = jdbc.queryForMap("SELECT title, body, href FROM notifications WHERE user_id = ?::uuid AND kind = 'NOTICE'", id);
		assertThat(n).containsEntry("title", "운영팀이 프로필을 수정했어요").containsEntry("body", "사유: 욕설 닉네임 · 소개")
				.containsEntry("href", "/me/profile");

		// 바뀐 게 없으면 기록 · 알림 없음
		edit(op, id, "{\"reason\":\"다시\",\"player\":{\"nickname\":\"CleanNick\"}}").andExpect(status().isOk());
		assertThat(auditCount(id)).isEqualTo(1);

		// 탈퇴 대기 회원은 409
		jdbc.update("UPDATE users SET status = 'WITHDRAWING', withdraw_requested_at = now() WHERE id = ?::uuid", id);
		edit(op, id, "{\"reason\":\"x\",\"player\":{\"bio\":\"y\"}}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("MEMBER_WITHDRAWING"));
	}

	@Test
	void 구단_정보_수정() throws Exception {
		Cookie sup = admin("mp-super@lftall.gg", "준호", "SUPER");
		Cookie org = signupOrg("mp-org@lftall.gg", "Bad Club");
		String id = userId("mp-org@lftall.gg");

		mvc.perform(get("/api/admin/members/" + id + "/profile").cookie(sup)).andExpect(status().isOk())
				.andExpect(jsonPath("$.kind").value("ORG"))
				.andExpect(jsonPath("$.org.name").value("Bad Club"))
				.andExpect(jsonPath("$.player").doesNotExist());

		// 구단은 org 로 (OrgForm 그대로), 인증 신청 칸은 무시, 로고는 새 파일로 못 바꿈
		edit(sup, id, "{\"reason\":\"x\",\"player\":{\"bio\":\"y\"}}").andExpect(status().isBadRequest());
		edit(sup, id, """
				{"reason":"사칭 이름","org":{"name":"Clean Club","game":"OW2","league":"AMATEUR","region":"KR",
				 "discord":"clean#1","email":"","links":[],"verify":"BUSINESS","logoUrl":"http://localhost:9000/lftall-public/l.png"}}""")
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ADMIN_IMAGE_DELETE_ONLY"));
		edit(sup, id, """
				{"reason":"사칭 이름","org":{"name":"Clean Club","game":"OW2","league":"AMATEUR","region":"KR",
				 "intro":"소개","discord":"clean#1","email":"","links":[],"verify":"BUSINESS"}}""")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.kind").value("ORG"))
				.andExpect(jsonPath("$.org.name").value("Clean Club"))
				.andExpect(jsonPath("$.org.discord").value("clean#1"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM org_verifications", Integer.class)).isZero();
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.name").value("Clean Club"));
		List<String> notes = jdbc.queryForList("SELECT note FROM audit_log WHERE target_id = ?", String.class, id);
		assertThat(notes).singleElement().asString().startsWith("사칭 이름 — 바꾼 칸: ").contains("name", "intro", "discord");
		assertThat(jdbc.queryForObject("SELECT href FROM notifications WHERE user_id = ?::uuid AND kind = 'NOTICE'",
				String.class, id)).isEqualTo("/me/org/edit");
	}

	private ResultActions edit(Cookie admin, String id, String body) throws Exception {
		return mvc.perform(patch("/api/admin/members/" + id + "/profile").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private long auditCount(String id) {
		return jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = '프로필 수정' AND target_id = ?",
				Long.class, id);
	}

	private String userId(String email) {
		return jdbc.queryForObject("SELECT id::text FROM users WHERE email = ?", String.class, email);
	}

	private Cookie admin(String email, String name, String level) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, ?, 'ACTIVE', ?, now())""", userId, name, email, level, totp.encrypt(secret));
		String challenge = JsonPath.read(mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.challenge");
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
