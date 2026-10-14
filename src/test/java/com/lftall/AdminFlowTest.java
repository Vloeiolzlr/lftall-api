package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.AdminBootstrap;
import com.lftall.admin.AdminBootstrap.Result;
import com.lftall.admin.Totp;

import jakarta.servlet.http.Cookie;

// 6-1 통합 테스트: 첫 SUPER → 비밀번호 + 2단계 인증 로그인 → 구단 인증 승인(배지 · 알림 · 처리 기록) /
// 비관리자 404 · 코드 재사용 · 5번 틀림 · 반려 후 재제출 · 비활성화하면 바로 끊김
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AdminFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AdminBootstrap bootstrap;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	@Order(1)
	void 첫_SUPER_로그인하고_구단_인증_승인() throws Exception {
		// 이메일 형식이 아니면 안 만듦 · 관리자가 없을 때만 만들어짐
		assertThat(bootstrap.createFirstSuper("vloeiolzlr", "Passw0rd!23", "준호")).isEqualTo(Result.SKIPPED_INVALID_EMAIL);
		assertThat(bootstrap.createFirstSuper("super@lftall.gg", "Passw0rd!23", "준호")).isEqualTo(Result.CREATED);
		assertThat(bootstrap.createFirstSuper("other@lftall.gg", "Passw0rd!23", "다른")).isEqualTo(Result.SKIPPED_ADMIN_EXISTS);

		// 일반 로그인으로는 못 들어옴 (2단계 인증 건너뛰기 금지) · 비밀번호 틀림 → 같은 401
		mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"super@lftall.gg\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
		mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"super@lftall.gg\",\"password\":\"wrong-password\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

		// 첫 로그인: 2단계 인증 등록 (QR 내용 → 비밀 키) → 코드가 맞으면 12시간 관리자 세션
		String body = adminLogin("super@lftall.gg");
		assertThat((Boolean) JsonPath.read(body, "$.setup")).isTrue();
		String secret = secretOf(JsonPath.read(body, "$.otpauthUrl"));
		String challenge = JsonPath.read(body, "$.challenge");
		long now = Totp.step(Instant.now());
		verify(challenge, wrongCode(secret, now))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_CODE"));
		MvcResult ok = verify(challenge, Totp.code(secret, now))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.role").value("ADMIN"))
				.andReturn();
		Cookie admin = ok.getResponse().getCookie("lftall_session");
		assertThat(admin.getMaxAge()).isEqualTo(12 * 3600);
		assertThat(ok.getResponse().getCookie("lftall_role").getValue()).isEqualTo("ADMIN");
		assertThat(jdbc.queryForObject("SELECT totp_secret FROM admin_accounts WHERE email = 'super@lftall.gg'",
				String.class)).startsWith("v1:").doesNotContain(secret); // 암호화해서 저장

		mvc.perform(get("/api/admin/me").cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("준호"))
				.andExpect(jsonPath("$.level").value("SUPER"));

		// 두 번째 로그인: 등록 단계 없음 · 한 번 쓴 코드는 다시 못 씀 · 다음 칸 코드는 됨
		String again = adminLogin("super@lftall.gg");
		assertThat((Boolean) JsonPath.read(again, "$.setup")).isFalse();
		assertThat(again).doesNotContain("otpauthUrl");
		verify(JsonPath.read(again, "$.challenge"), Totp.code(secret, now))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_CODE"));
		verify(JsonPath.read(again, "$.challenge"), Totp.code(secret, now + 1)).andExpect(status().isOk());

		// 구단이 인증 신청 → 대기 목록에 보임
		Cookie org = signupOrg("admin-flow-org@lftall.gg", "Radiant X");
		String orgId = submitVerification(org, "Radiant X");
		String list = mvc.perform(get("/api/admin/verifications").param("status", "PENDING").cookie(admin))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> mine = JsonPath.read(list, "$[?(@.orgId == '" + orgId + "')]");
		assertThat(mine).hasSize(1);
		Map<String, Object> v = mine.getFirst();
		assertThat(v.get("initials")).isEqualTo("RX");
		assertThat(v.get("game")).isEqualTo("오버워치 2");
		assertThat(v.get("level")).isEqualTo("아마추어");
		assertThat(v.get("region")).isEqualTo("한국");
		assertThat(v.get("applicantEmail")).isEqualTo("admin-flow-org@lftall.gg");
		assertThat(Instant.parse((String) v.get("submittedAt"))).isBefore(Instant.now().plusSeconds(1));
		assertThat(v).doesNotContainKey("resubmit");
		String verificationId = (String) v.get("verificationId");
		assertThat((String) JsonPath.read(v, "$.docs[0].type")).isEqualTo("사업자등록증");
		assertThat((String) JsonPath.read(v, "$.docs[0].fileName")).isEqualTo("사업자등록증.pdf");
		assertThat((String) JsonPath.read(v, "$.docs[0].ext")).isEqualTo("PDF");
		assertThat((String) JsonPath.read(v, "$.docs[0].url")).contains("/api/admin/uploads/");

		// 승인 → 배지 · 구단 알림 · 처리 기록
		mvc.perform(post("/api/admin/verifications/" + verificationId + "/approve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"사업자등록증 확인\"}"))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.verified").value(true));
		mvc.perform(get("/api/notifications").cookie(org))
				.andExpect(jsonPath("$[0].kind").value("NOTICE"))
				.andExpect(jsonPath("$[0].title").value("구단 인증이 승인됐어요"))
				.andExpect(jsonPath("$[0].href").value("/me/org"));
		mvc.perform(get("/api/admin/verifications").param("status", "APPROVED").cookie(admin))
				.andExpect(jsonPath("$[?(@.verificationId == '" + verificationId + "')].decidedBy").value("최고관리자 준호"))
				.andExpect(jsonPath("$[?(@.verificationId == '" + verificationId + "')].decisionNote").value("사업자등록증 확인"));
		Map<String, Object> log = jdbc.queryForMap("""
				SELECT actor_name, action, category, tone, target_label, note, link, host(ip) AS ip
				  FROM audit_log WHERE target_id = ?""", verificationId);
		assertThat(log).containsEntry("actor_name", "최고관리자 준호").containsEntry("action", "승인")
				.containsEntry("category", "REVIEW").containsEntry("tone", "approve")
				.containsEntry("target_label", "구단 인증 · Radiant X").containsEntry("note", "사업자등록증 확인")
				.containsEntry("link", "verify").containsEntry("ip", "127.0.0.1");

		// 이미 처리됨 → 409 · 처리 기록은 고칠 수도 지울 수도 없음
		mvc.perform(post("/api/admin/verifications/" + verificationId + "/approve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_DECIDED"));
		assertThatThrownBy(() -> jdbc.update("UPDATE audit_log SET note = 'x' WHERE target_id = ?", verificationId))
				.hasMessageContaining("audit_log");
		assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_log WHERE target_id = ?", verificationId))
				.hasMessageContaining("audit_log");
	}

	@Test
	@Order(2)
	void 비관리자는_404_반려하면_재제출_비활성화하면_끊김() throws Exception {
		Cookie org = signupOrg("admin-deny-org@lftall.gg", "Team Nightfall");
		Cookie player = signupPlayer("admin-deny-player@lftall.gg", "AdminDenyPlayer");

		// 비로그인 · 선수 · 구단 → 관리자 API 는 전부 404 (있는지도 숨김)
		for (Cookie c : new Cookie[] { null, player, org }) {
			var me = get("/api/admin/me");
			var list = get("/api/admin/verifications");
			if (c != null) {
				me.cookie(c);
				list.cookie(c);
			}
			mvc.perform(me).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
			mvc.perform(list).andExpect(status().isNotFound());
		}
		mvc.perform(post("/api/admin/verifications/" + UUID.randomUUID() + "/approve").cookie(org)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"\"}"))
				.andExpect(status().isNotFound());

		// 운영자 (2단계 인증을 이미 등록한 상태로 넣음)
		String secret = Totp.newSecret();
		operator("seoyeon@lftall.gg", "서연", secret);

		// 코드 5번 틀리면 challenge 폐기 → 비밀번호부터 다시
		String bad = JsonPath.read(adminLogin("seoyeon@lftall.gg"), "$.challenge");
		long now = Totp.step(Instant.now());
		for (int i = 0; i < 4; i++) {
			verify(bad, wrongCode(secret, now)).andExpect(jsonPath("$.code").value("INVALID_CODE"));
		}
		verify(bad, wrongCode(secret, now)).andExpect(jsonPath("$.code").value("TOO_MANY_ATTEMPTS"));
		verify(bad, Totp.code(secret, now)).andExpect(jsonPath("$.code").value("CHALLENGE_EXPIRED"));

		Cookie admin = verify(JsonPath.read(adminLogin("seoyeon@lftall.gg"), "$.challenge"), Totp.code(secret, now))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
		mvc.perform(get("/api/admin/me").cookie(admin)).andExpect(jsonPath("$.level").value("OPERATOR"));

		// 반려 (재제출 허용) → 구단에 안내문 그대로 · 배지 없음
		String orgId = submitVerification(org, "Team Nightfall");
		String first = pendingIdOf(admin, orgId);
		mvc.perform(post("/api/admin/verifications/" + first + "/reject").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"reasons\":[],\"message\":\"x\",\"allowResubmit\":true}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post("/api/admin/verifications/" + first + "/reject").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"reasons":["서류 식별 불가"],"message":"서류를 보완해 다시 제출해 주세요.","allowResubmit":true}"""))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.verified").value(false));
		mvc.perform(get("/api/notifications").cookie(org))
				.andExpect(jsonPath("$[0].title").value("구단 인증이 반려됐어요"))
				.andExpect(jsonPath("$[0].body").value("서류를 보완해 다시 제출해 주세요."));
		assertThat(jdbc.queryForObject("SELECT action FROM audit_log WHERE target_id = ?", String.class, first))
				.isEqualTo("반려");

		// 재제출 → 목록에 resubmit · 이전 반려 요약
		submitVerification(org, "Team Nightfall");
		String second = pendingIdOf(admin, orgId);
		String list = mvc.perform(get("/api/admin/verifications").cookie(admin))
				.andReturn().getResponse().getContentAsString();
		assertThat((List<Boolean>) JsonPath.read(list, "$[?(@.verificationId == '" + second + "')].resubmit"))
				.containsExactly(true);
		assertThat((List<String>) JsonPath.read(list, "$[?(@.verificationId == '" + second + "')].history"))
				.singleElement().asString().endsWith(" 반려 · 서류 식별 불가 (운영자 서연)");
		assertThat((List<String>) JsonPath.read(list, "$[?(@.verificationId == '" + first + "')].decisionNote"))
				.containsExactly("서류 식별 불가 · 재제출 가능");

		// 비활성화 → 세션 바로 끊김 · 로그인도 안 됨
		jdbc.update("""
				UPDATE admin_accounts SET status = 'DISABLED', disabled_at = now() WHERE email = 'seoyeon@lftall.gg'""");
		mvc.perform(get("/api/admin/me").cookie(admin)).andExpect(status().isNotFound());
		mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"seoyeon@lftall.gg\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isUnauthorized());
	}

	// ─────────── 도우미 ───────────

	private String adminLogin(String email) throws Exception {
		return mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
	}

	private org.springframework.test.web.servlet.ResultActions verify(String challenge, String code) throws Exception {
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + code + "\"}"));
	}

	/** otpauth://totp/LFTALL%3A…?secret=XXXX&issuer=… → XXXX */
	private static String secretOf(String otpauthUrl) {
		String q = URLDecoder.decode(otpauthUrl.substring(otpauthUrl.indexOf('?') + 1), StandardCharsets.UTF_8);
		for (String kv : q.split("&")) {
			if (kv.startsWith("secret=")) {
				return kv.substring(7);
			}
		}
		throw new AssertionError(otpauthUrl);
	}

	/** 앞뒤 칸 어디에도 맞지 않는 6자리 */
	private static String wrongCode(String secret, long step) {
		var valid = List.of(Totp.code(secret, step - 1), Totp.code(secret, step), Totp.code(secret, step + 1));
		for (int n = 0;; n++) {
			String c = String.format("%06d", n);
			if (!valid.contains(c)) {
				return c;
			}
		}
	}

	private void operator(String email, String name, String secret) {
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, 'OPERATOR', 'ACTIVE', ?, now())""", userId, name, email, totp.encrypt(secret));
	}

	private String pendingIdOf(Cookie admin, String orgId) throws Exception {
		String list = mvc.perform(get("/api/admin/verifications").param("status", "PENDING").cookie(admin))
				.andReturn().getResponse().getContentAsString();
		List<String> ids = JsonPath.read(list, "$[?(@.orgId == '" + orgId + "')].verificationId");
		assertThat(ids).hasSize(1);
		return ids.getFirst();
	}

	/** 구단 정보 + 사업자 서류로 인증 신청 → orgId */
	private String submitVerification(Cookie org, String name) throws Exception {
		String doc = JsonPath.read(mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "biz.pdf", "application/pdf",
						"%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes()))
				.param("purpose", "VERIFY_DOC").cookie(org))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.url");
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"%s","game":"OW2","league":"AMATEUR","region":"KR","founded":"2023","intro":"",
				 "discord":"team#0001","email":"team@lftall.gg","links":[],"verify":"BUSINESS",
				 "verifyRef":"220-81-12345","verifyFileUrl":"%s"}""".formatted(name, doc)))
				.andExpect(status().isOk());
		return JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org)).andReturn().getResponse()
				.getContentAsString(), "$.orgId");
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
