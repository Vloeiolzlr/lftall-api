package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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

// #144 잘못 가입한 회원 역할 바꾸기: 비관리자 404 · 잘못된 값 400 · 선수 → 주최자 (세션 끊김 · 다시 로그인하면 HOST ·
// 처리 기록 · 알림) · 주최자 → 구단 → 선수 (줄 만들고 지우기, 닉네임 겹치면 숫자) · 활동 있으면 409
@SpringBootTest(properties = "lftall.test.db=member-role")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberRoleFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 선수를_주최자로_바꾸면_세션이_끊기고_다시_로그인하면_HOST() throws Exception {
		Cookie operator = admin("role-op1@lftall.gg", "민지");
		Cookie player = signup("role-p1@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"RcWrongPick\"");
		String id = userId("role-p1@lftall.gg");

		// 비관리자 404 · 없는 회원 404 · 잘못된 값 400
		role(player, id, "HOST", "잘못 가입").andExpect(status().isNotFound());
		role(operator, UUID.randomUUID().toString(), "HOST", "잘못 가입").andExpect(status().isNotFound());
		role(operator, id, "ADMIN", "잘못 가입").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		role(operator, id, "HOST", " ").andExpect(status().isBadRequest());
		role(operator, id, "PLAYER", "잘못 가입").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("SAME_ROLE"));

		role(operator, id, "HOST", "주최자로 가입하려다 잘못 고름 (문의 메일)").andExpect(status().isNoContent());

		assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?::uuid", String.class, id)).isEqualTo("HOST");
		assertThat(count("SELECT count(*) FROM player_profiles WHERE user_id = ?::uuid", id)).isZero();
		// 세션 끊김 → 예전 쿠키 401, 다시 로그인하면 주최자
		mvc.perform(get("/api/auth/me").cookie(player)).andExpect(status().isUnauthorized());
		Cookie again = login("role-p1@lftall.gg");
		mvc.perform(get("/api/auth/me").cookie(again)).andExpect(status().isOk())
				.andExpect(jsonPath("$.role").value("HOST"));
		// 처리 기록 · 회원 알림
		Map<String, Object> log = jdbc.queryForMap(
				"SELECT action, category, target_label, note, link FROM audit_log WHERE target_id = ?", id);
		assertThat(log).containsEntry("action", "역할 변경 (선수 → 주최자)").containsEntry("category", "CONTENT")
				.containsEntry("target_label", "회원 · RcWrongPick")
				.containsEntry("note", "주최자로 가입하려다 잘못 고름 (문의 메일)").containsEntry("link", "members");
		assertThat(jdbc.queryForObject("""
				SELECT title FROM notifications WHERE user_id = ?::uuid ORDER BY created_at DESC LIMIT 1""",
				String.class, id)).isEqualTo("회원 종류가 주최자로 바뀌었어요");

		// 주최자 → 구단: 구단 줄 (이름 = 지금 이름, 게임 비움)
		role(operator, id, "ORG", "구단 운영자였음").andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT name FROM orgs WHERE owner_user_id = ?::uuid", String.class, id))
				.isEqualTo("RcWrongPick");
		assertThat(jdbc.queryForObject("SELECT cardinality(games) FROM orgs WHERE owner_user_id = ?::uuid",
				Integer.class, id)).isZero();
		assertThat(jdbc.queryForObject("""
				SELECT title FROM notifications WHERE user_id = ?::uuid ORDER BY created_at DESC LIMIT 1""",
				String.class, id)).isEqualTo("회원 종류가 구단으로 바뀌었어요");

		// 구단 → 선수: 구단 줄 지우고 프로필 줄 (목록에는 안 나옴 — 아직 저장 전)
		role(operator, id, "PLAYER", "다시 선수로").andExpect(status().isNoContent());
		assertThat(count("SELECT count(*) FROM orgs WHERE owner_user_id = ?::uuid", id)).isZero();
		assertThat(jdbc.queryForObject("""
				SELECT nickname::text FROM player_profiles WHERE user_id = ?::uuid AND first_saved_at IS NULL""",
				String.class, id)).isEqualTo("RcWrongPick");
	}

	@Test
	void 구단을_선수로_바꿀_때_닉네임이_겹치면_숫자를_붙인다() throws Exception {
		Cookie operator = admin("role-op2@lftall.gg", "서연");
		signup("role-p2@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"RcSameName\"");
		signup("role-o2@lftall.gg", "\"role\":\"ORG\",\"orgName\":\"RcSameName\",\"gameTitles\":[\"OW2\"]");
		String id = userId("role-o2@lftall.gg");

		role(operator, id, "PLAYER", "선수로 가입하려 했음").andExpect(status().isNoContent());

		String nick = jdbc.queryForObject("SELECT nickname::text FROM player_profiles WHERE user_id = ?::uuid",
				String.class, id);
		assertThat(nick).matches("RcSameName\\d{4}");
		assertThat(jdbc.queryForObject("SELECT display_name FROM users WHERE id = ?::uuid", String.class, id))
				.isEqualTo(nick);
	}

	@Test
	void 지금_역할로_활동이_있으면_409() throws Exception {
		Cookie operator = admin("role-op3@lftall.gg", "준호");
		signup("role-p3@lftall.gg", "\"role\":\"PLAYER\",\"nickname\":\"RcSavedOne\"");
		String id = userId("role-p3@lftall.gg");
		jdbc.update("UPDATE player_profiles SET first_saved_at = now() WHERE user_id = ?::uuid", id);

		role(operator, id, "ORG", "구단이었음").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ROLE_HAS_ACTIVITY"))
				.andExpect(jsonPath("$.message").value("선수 활동이 있어 바꿀 수 없어요: 프로필 저장"));
		// 아무것도 안 바뀜
		assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?::uuid", String.class, id))
				.isEqualTo("PLAYER");
		assertThat(count("SELECT count(*) FROM player_profiles WHERE user_id = ?::uuid", id)).isOne();
		assertThat(count("SELECT count(*) FROM audit_log WHERE target_id = ?", id)).isZero();
	}

	// ─────────── 도우미 ───────────

	private ResultActions role(Cookie admin, String id, String role, String reason) throws Exception {
		return mvc.perform(post("/api/admin/members/" + id + "/role").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"role\":\"" + role + "\",\"reason\":\"" + reason + "\"}"));
	}

	private long count(String sql, String id) {
		return jdbc.queryForObject(sql, Long.class, id);
	}

	private String userId(String email) {
		return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email).toString();
	}

	private Cookie signup(String email, String fields) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23",%s,"agreedToTerms":true}
				""".formatted(email, fields)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie login(String email) throws Exception {
		return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	/** 2단계 인증을 등록한 운영자를 넣고 로그인 → 관리자 세션 쿠키 */
	private Cookie admin(String email, String name) throws Exception {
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

}
