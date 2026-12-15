package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;

import jakarta.servlet.http.Cookie;

// #193 관리자 구단 숨기기 · 다시 보이기: 숨기면 구단 목록 · 구단 페이지 · 공고 목록 · 상세 · 지원에서 빠지고 새 공고는 409,
// 주인은 /api/orgs/me 에서 사유를 봄 · 알림 · 처리 기록 / 다시 보이기 하면 원래대로 / 비관리자 404 · 선수 회원 404
@SpringBootTest(properties = "lftall.test.db=org-hide")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrgHideFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 구단_숨기면_공고도_안_보이고_다시_보이기() throws Exception {
		Cookie operator = admin("ohide-op@lftall.gg", "민지");
		Cookie org = signupOrg("ohide-org@lftall.gg", "kim55838487");
		Cookie player = signupPlayer("ohide-p@lftall.gg", "OhPlayer");
		String memberId = userId("ohide-org@lftall.gg");
		String playerId = userId("ohide-p@lftall.gg");
		String orgId = JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org))
				.andExpect(jsonPath("$.hidden").doesNotExist())
				.andExpect(jsonPath("$.hiddenReason").doesNotExist())
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		String postingId = create(org, "숨김 테스트 탱커");

		// 비관리자 404 · 선수 회원 404 · 사유 없으면 400
		hide(player, memberId, "이름 정리").andExpect(status().isNotFound());
		hide(operator, playerId, "이름 정리").andExpect(status().isNotFound());
		mvc.perform(post("/api/admin/members/" + memberId + "/org/hide").cookie(operator)
				.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\" \"}"))
				.andExpect(status().isBadRequest());

		// 숨기기 → 두 번째는 409
		hide(operator, memberId, "구단 이름이 이메일 아이디예요").andExpect(status().isNoContent());
		hide(operator, memberId, "또").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_HIDDEN"));

		// 남에게는 구단 목록 · 구단 페이지 · 공고 목록 · 상세 · 지원 모두 안 보임
		assertThat(mvc.perform(get("/api/orgs")).andReturn().getResponse().getContentAsString()).doesNotContain(orgId);
		mvc.perform(get("/api/orgs/" + orgId).cookie(player)).andExpect(status().isNotFound());
		assertThat(mvc.perform(get("/api/postings")).andReturn().getResponse().getContentAsString())
				.doesNotContain(postingId);
		mvc.perform(get("/api/postings/" + postingId).cookie(player)).andExpect(status().isNotFound());
		mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"지원합니다\"}"))
				.andExpect(status().isNotFound());

		// 주인은 사유를 보고, 자기 공고는 보이고, 새 공고는 409
		mvc.perform(get("/api/orgs/me").cookie(org))
				.andExpect(jsonPath("$.hidden").value(true))
				.andExpect(jsonPath("$.hiddenReason").value("구단 이름이 이메일 아이디예요"));
		mvc.perform(get("/api/postings/" + postingId).cookie(org)).andExpect(status().isOk());
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content(posting("새 공고")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ORG_HIDDEN"));

		// 관리자 회원 상세 · 알림 · 처리 기록
		mvc.perform(get("/api/admin/members/" + memberId + "/profile").cookie(operator))
				.andExpect(jsonPath("$.kind").value("ORG"))
				.andExpect(jsonPath("$.orgHidden.reason").value("구단 이름이 이메일 아이디예요"))
				.andExpect(jsonPath("$.orgHidden.hiddenAt").exists());
		assertThat(lastTitle("ohide-org@lftall.gg")).isEqualTo("구단이 비공개 처리됐어요");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = '구단 숨김' AND target_id = ?",
				Integer.class, memberId)).isEqualTo(1);

		// 다시 보이기 → 원래대로, 두 번째는 409
		mvc.perform(post("/api/admin/members/" + memberId + "/org/unhide").cookie(operator))
				.andExpect(status().isNoContent());
		mvc.perform(post("/api/admin/members/" + memberId + "/org/unhide").cookie(operator))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_HIDDEN"));
		mvc.perform(get("/api/postings/" + postingId).cookie(player)).andExpect(status().isOk());
		mvc.perform(get("/api/orgs/" + orgId).cookie(player)).andExpect(status().isOk());
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.hidden").doesNotExist());
		mvc.perform(get("/api/admin/members/" + memberId + "/profile").cookie(operator))
				.andExpect(jsonPath("$.orgHidden").doesNotExist());
		assertThat(lastTitle("ohide-org@lftall.gg")).isEqualTo("구단이 다시 공개됐어요");
	}

	private org.springframework.test.web.servlet.ResultActions hide(Cookie who, String memberId, String reason)
			throws Exception {
		return mvc.perform(post("/api/admin/members/" + memberId + "/org/hide").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + reason + "\"}"));
	}

	private String userId(String email) {
		return jdbc.queryForObject("SELECT id::text FROM users WHERE email = ?", String.class, email);
	}

	private String lastTitle(String email) {
		return jdbc.queryForObject("""
				SELECT n.title FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = ? ORDER BY n.created_at DESC, n.id DESC LIMIT 1""", String.class, email);
	}

	private String create(Cookie org, String title) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(posting(title)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");
	}

	private static String posting(String title) {
		return """
				{"title":"%s","level":"AMATEUR","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"다이아",
				 "career":"무관","employmentType":"정규","region":"한국","deadline":"","always":true,
				 "discord":"hide#0001","email":"","status":"OPEN",
				 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"탱커를 찾습니다.","items":[""]}]}""".formatted(title);
	}

	/** 2단계 인증을 등록한 관리자를 넣고 로그인 → 관리자 세션 쿠키 */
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
