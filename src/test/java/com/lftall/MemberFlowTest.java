package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import com.lftall.admin.MemberJob;
import com.lftall.admin.Totp;

import jakarta.servlet.http.Cookie;

// 6-5 통합 테스트: 회원 목록 · 검색 → 경고 3회 자동 7일 정지 → 해제 → 정지 기간 바꾸기 · 영구는 SUPER 만 /
// 탈퇴 (SUPER 만 · 세션 끊김 · 탈퇴 대기 회원 409) · 기간 끝난 정지 자동 해제 · 비관리자 404
// 관리자를 만들어서 다른 테스트("관리자 없음")와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = "lftall.test.db=member")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MemberFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	MemberJob job;

	@Test
	void 목록_경고_자동정지_해제_정지바꾸기() throws Exception {
		Cookie operator = admin("member-op1@lftall.gg", "민지", "OPERATOR");
		Cookie sup = admin("member-super1@lftall.gg", "준호", "SUPER");
		Cookie player = signupPlayer("member-p1@lftall.gg", "MbHaewol");
		signupOrg("member-org1@lftall.gg", "Mb Club");
		String playerId = userId("member-p1@lftall.gg");

		// 비관리자 404 · 잘못된 필터 400
		mvc.perform(get("/api/admin/members").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/members").param("role", "ADMIN").cookie(operator))
				.andExpect(status().isBadRequest());

		// 목록 — Member 모양, 시간은 ISO, 관리자 계정은 없음
		Map<String, Object> m = member(operator, "mbhaewol");
		assertThat(m).containsEntry("memberId", playerId).containsEntry("name", "MbHaewol")
				.containsEntry("role", "PLAYER").containsEntry("email", "member-p1@lftall.gg")
				.containsEntry("status", "ACTIVE").containsEntry("loginMethod", "이메일")
				.containsEntry("discord", "미연결").containsEntry("warns", 0).containsEntry("applies", 0)
				.doesNotContainKey("suspend").doesNotContainKey("verified");
		assertThat(Instant.parse((String) m.get("lastSeenAt"))).isBefore(Instant.now().plusSeconds(1));
		// profileId = 공개 화면 id (선수 /players/{id}) — 회원 id 와 다름
		assertThat(m).containsEntry("profileId", jdbc.queryForObject(
				"SELECT id::text FROM player_profiles WHERE user_id = ?::uuid", String.class, playerId));
		assertThat(m.get("profileId")).isNotEqualTo(playerId);
		assertThat((List<?>) m.get("history")).isEmpty();
		// 알림 스위치 (#106) — 설정 화면 기본값: 이메일 전부 꺼짐 · DM 은 신청 · 결과 · 대전 · 공고만
		assertThat((List<String>) JsonPath.read(m, "$.alerts[*].alertId"))
				.containsExactly("APPLY", "RESULT", "WAR", "POSTING", "NOTICE", "REPORT");
		assertThat((List<Boolean>) JsonPath.read(m, "$.alerts[*].email")).containsOnly(false);
		assertThat((List<Boolean>) JsonPath.read(m, "$.alerts[*].dm")).containsExactly(true, true, true, true, false, false);
		// 회원이 바꾼 값이 보임
		jdbc.update("INSERT INTO alert_prefs (user_id, kind, email, dm) VALUES (?::uuid, 'NOTICE', true, false)", playerId);
		assertThat((List<Boolean>) JsonPath.read(member(operator, "mbhaewol"), "$.alerts[?(@.alertId == 'NOTICE')].email"))
				.containsExactly(true);
		String orgs = mvc.perform(get("/api/admin/members").param("q", "Mb Cl").param("role", "ORG").cookie(operator))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat((List<String>) JsonPath.read(orgs, "$[*].name")).containsExactly("Mb Club");
		assertThat((List<Boolean>) JsonPath.read(orgs, "$[*].verified")).containsExactly(false);
		// 구단은 /orgs/{id} 의 id
		assertThat((List<String>) JsonPath.read(orgs, "$[*].profileId")).containsExactly(
				jdbc.queryForObject("SELECT id::text FROM orgs WHERE name = 'Mb Club'", String.class));
		String admins = mvc.perform(get("/api/admin/members").param("q", "member-op1").cookie(operator))
				.andReturn().getResponse().getContentAsString();
		assertThat((List<?>) JsonPath.read(admins, "$")).isEmpty();

		// 경고 3회 → 3회째 자동 7일 정지 (관리자 없이 이력) · 회원 알림 · 처리 기록
		warn(operator, playerId).andExpect(status().isNoContent());
		warn(operator, playerId).andExpect(status().isNoContent());
		warn(operator, playerId).andExpect(status().isNoContent());
		m = member(operator, "MbHaewol");
		assertThat(m).containsEntry("status", "SUSPENDED").containsEntry("warns", 3);
		assertThat((String) JsonPath.read(m, "$.suspend.days")).isEqualTo("7");
		assertThat((String) JsonPath.read(m, "$.suspend.by")).isEqualTo("자동");
		assertThat((String) JsonPath.read(m, "$.suspend.reason")).isEqualTo("경고 3회 누적");
		assertThat((List<String>) JsonPath.read(m, "$.history[*].action"))
				.containsExactly("정지 7일", "경고", "경고", "경고");
		assertThat((String) JsonPath.read(m, "$.history[1].by")).isEqualTo("운영자 민지");
		assertThat((String) JsonPath.read(m, "$.history[1].note")).isEqualTo("스팸·광고 — 반복 광고");
		mvc.perform(get("/api/auth/me").cookie(player)).andExpect(status().isUnauthorized());
		assertThat(jdbc.queryForList("""
				SELECT title FROM notifications WHERE user_id = ?::uuid AND kind = 'NOTICE' ORDER BY created_at""",
				String.class, UUID.fromString(playerId))).hasSize(4).last().asString().contains("경고 3회");
		// 정지된 회원에게도 이메일이 나감 (스위치 무시, 로그인 이메일을 적어 둠)
		assertThat(jdbc.queryForList("""
				SELECT email_to FROM notification_deliveries WHERE user_id = ?::uuid AND channel = 'EMAIL'""",
				String.class, UUID.fromString(playerId))).contains("member-p1@lftall.gg");
		assertThat(jdbc.queryForMap("""
				SELECT action, category, target_label, link FROM audit_log
				 WHERE target_id = ? ORDER BY at, id LIMIT 1""", playerId))
				.containsEntry("action", "경고").containsEntry("category", "SANCTION")
				.containsEntry("target_label", "회원 · MbHaewol").containsEntry("link", "members");

		// 운영자: 영구 정지 403 · 해제는 됨 (경고 수 그대로) · 정지 중 아니면 409
		suspend(operator, playerId, "PERM").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("SUPER_ONLY"));
		suspend(operator, playerId, "5").andExpect(status().isBadRequest());
		unsuspend(operator, playerId).andExpect(status().isNoContent());
		assertThat(jdbc.queryForMap("SELECT status, warn_count FROM users WHERE id = ?::uuid",
				UUID.fromString(playerId))).containsEntry("status", "ACTIVE").containsEntry("warn_count", 3);
		unsuspend(operator, playerId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_SUSPENDED"));

		// 정지 30일 → 3일로 바꾸면 새 기간 (지금부터) · 영구 정지 → 운영자는 바꾸기 · 해제 403, SUPER 는 됨
		suspend(operator, playerId, "30").andExpect(status().isNoContent());
		suspend(operator, playerId, "3").andExpect(status().isNoContent());
		Instant until = jdbc.queryForObject("SELECT suspended_until FROM users WHERE id = ?::uuid",
				java.sql.Timestamp.class, UUID.fromString(playerId)).toInstant();
		assertThat(until).isBefore(Instant.now().plusSeconds(4 * 86_400));
		suspend(sup, playerId, "PERM").andExpect(status().isNoContent());
		assertThat(member(operator, "MbHaewol")).extracting(x -> JsonPath.read(x, "$.suspend.days")).isEqualTo("PERM");
		suspend(operator, playerId, "7").andExpect(status().isForbidden());
		unsuspend(operator, playerId).andExpect(status().isForbidden());
		unsuspend(sup, playerId).andExpect(status().isNoContent());
		assertThat(jdbc.queryForMap("SELECT action, category FROM audit_log WHERE target_id = ? AND action = '영구 정지'",
				playerId)).containsEntry("category", "IRREVERSIBLE");
	}

	@Test
	void 탈퇴는_SUPER만_자동해제() throws Exception {
		Cookie operator = admin("member-op2@lftall.gg", "서연", "OPERATOR");
		Cookie sup = admin("member-super2@lftall.gg", "총괄", "SUPER");
		Cookie org = signupOrg("member-org2@lftall.gg", "Mb Leaving");
		signupPlayer("member-p2@lftall.gg", "MbNight");
		String orgUser = userId("member-org2@lftall.gg");
		String playerId = userId("member-p2@lftall.gg");

		// 없는 회원 · 관리자 계정 404
		warn(operator, UUID.randomUUID().toString()).andExpect(status().isNotFound());
		warn(operator, userId("member-super2@lftall.gg")).andExpect(status().isNotFound());

		// 탈퇴: 운영자 403 · SUPER 는 됨 → 세션 끊김 · 탈퇴 대기 회원은 경고 · 정지 409 · 또 탈퇴 409
		withdraw(operator, orgUser).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUPER_ONLY"));
		withdraw(sup, orgUser).andExpect(status().isNoContent());
		mvc.perform(get("/api/auth/me").cookie(org)).andExpect(status().isUnauthorized());
		warn(operator, orgUser).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MEMBER_WITHDRAWING"));
		suspend(sup, orgUser, "7").andExpect(status().isConflict());
		withdraw(sup, orgUser).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_WITHDRAWING"));
		String withdrawing = mvc.perform(get("/api/admin/members").param("status", "withdrawing").param("q", "Mb")
				.cookie(operator)).andReturn().getResponse().getContentAsString();
		assertThat((List<String>) JsonPath.read(withdrawing, "$[*].name")).containsExactly("Mb Leaving");
		assertThat((List<String>) JsonPath.read(withdrawing, "$[0].history[*].action")).containsExactly("탈퇴 처리");
		assertThat(Instant.parse(JsonPath.read(withdrawing, "$[0].withdrawRequestedAt"))).isBefore(Instant.now().plusSeconds(1));

		// 기간이 끝난 정지 → 오늘 끝남 목록 → 작업이 풀어 줌 (이력 "기간 만료" · 자동 · 알림)
		suspend(operator, playerId, "3").andExpect(status().isNoContent());
		jdbc.update("UPDATE users SET suspended_until = now() - interval '1 minute' WHERE id = ?::uuid",
				UUID.fromString(playerId));
		String expiring = mvc.perform(get("/api/admin/members").param("status", "EXPIRING").cookie(operator))
				.andReturn().getResponse().getContentAsString();
		assertThat((List<String>) JsonPath.read(expiring, "$[*].name")).contains("MbNight");
		assertThat((List<Boolean>) JsonPath.read(expiring, "$[?(@.name == 'MbNight')].suspend.expiresToday"))
				.containsExactly(true);
		job.run();
		Map<String, Object> m = member(operator, "MbNight");
		assertThat(m).containsEntry("status", "ACTIVE").doesNotContainKey("suspend");
		assertThat((String) JsonPath.read(m, "$.history[0].action")).isEqualTo("정지 해제");
		assertThat((String) JsonPath.read(m, "$.history[0].note")).isEqualTo("기간 만료");
		assertThat((String) JsonPath.read(m, "$.history[0].by")).isEqualTo("자동");
		assertThat(jdbc.queryForObject("""
				SELECT title FROM notifications WHERE user_id = ?::uuid ORDER BY created_at DESC LIMIT 1""",
				String.class, UUID.fromString(playerId))).isEqualTo("계정 이용 제한이 풀렸어요");
	}

	// ─────────── 도우미 ───────────

	private ResultActions warn(Cookie admin, String id) throws Exception {
		return mvc.perform(post("/api/admin/members/" + id + "/warn").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"reason\":\"스팸·광고\",\"message\":\"경고 1회가 기록되었습니다.\",\"memo\":\"반복 광고\"}"));
	}

	private ResultActions suspend(Cookie admin, String id, String days) throws Exception {
		return mvc.perform(post("/api/admin/members/" + id + "/suspend").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"days\":\"" + days + "\",\"reason\":\"욕설·비하\",\"message\":\"정지되었습니다.\",\"memo\":\"\"}"));
	}

	private ResultActions unsuspend(Cookie admin, String id) throws Exception {
		return mvc.perform(post("/api/admin/members/" + id + "/unsuspend").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"이의 신청 받아들임\"}"));
	}

	private ResultActions withdraw(Cookie admin, String id) throws Exception {
		return mvc.perform(post("/api/admin/members/" + id + "/withdraw").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"본인 요청 (문의 #1038)\"}"));
	}

	/** 이름 검색 → 한 명 */
	private Map<String, Object> member(Cookie admin, String q) throws Exception {
		String list = mvc.perform(get("/api/admin/members").param("q", q).cookie(admin))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> found = JsonPath.read(list, "$");
		assertThat(found).hasSize(1);
		return found.getFirst();
	}

	private String userId(String email) {
		return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email).toString();
	}

	/** 2단계 인증을 등록한 관리자를 넣고 로그인 → 관리자 세션 쿠키 */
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
