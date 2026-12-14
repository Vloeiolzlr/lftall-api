package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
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

// 6-3 통합 테스트: 신고 3명 → 한 묶음 · 긴급 · 자동 감지 → 관리자 목록 → 경고(숨김 · 주인 / 신고자 알림 · 처리 기록) →
// 처리 끝나면 다시 신고 가능 (V15) / 정지(영구는 SUPER 만 · 로그인 막힘) · 경고 3회 자동 7일 정지 · 기각 · 비관리자 404
// 관리자 · 공고를 만들어서 다른 테스트("관리자 없음" · 공고 수)와 섞이지 않게 따로 DB 를 씀 (properties 가 다르면 컨텍스트 · 컨테이너가 따로)
@SpringBootTest(properties = "lftall.test.db=report")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReportFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 신고_묶기_경고_다시_신고() throws Exception {
		Cookie admin = admin("report-op1@lftall.gg", "민지", "OPERATOR");
		Cookie org = signupOrg("report-org1@lftall.gg", "Boost Club");
		String postingId = posting(org, "대리 랭크 구합니다", "오픈채팅 open.kakao.com/o/sABC 로 연락, 선입금 시 할인");
		Cookie p1 = signupPlayer("report-p1@lftall.gg", "RpHaewol");
		Cookie p2 = signupPlayer("report-p2@lftall.gg", "RpOwTank");
		Cookie p3 = signupPlayer("report-p3@lftall.gg", "RpMint");

		// 실패: 비로그인 401 · 내 공고 400 · 목록에 없는 사유 400 · 기타 5자 미만 400 · 없는 대상 404
		report(null, "공고", postingId, "허위 정보", "").andExpect(status().isUnauthorized());
		mvc.perform(get("/api/reports/mine").param("kind", "공고").param("targetId", postingId))
				.andExpect(status().isUnauthorized());
		report(org, "공고", postingId, "허위 정보", "").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("CANNOT_REPORT_OWN"));
		report(p1, "공고", postingId, "구단 사칭", "").andExpect(status().isBadRequest());
		report(p1, "공고", postingId, "기타", "짧음").andExpect(status().isBadRequest());
		report(p1, "공고", UUID.randomUUID().toString(), "허위 정보", "").andExpect(status().isNotFound());

		// 신고 3명 → 묶음 하나 · 신고자 3명이라 긴급 · 같은 사람 또 → 409
		mvc.perform(get("/api/reports/mine").param("kind", "공고").param("targetId", postingId).cookie(p1))
				.andExpect(jsonPath("$.reported").value(false));
		report(p1, "공고", postingId, "연락처 외부 유도", "오픈채팅으로 유도합니다").andExpect(status().isNoContent());
		report(p2, "POSTING", postingId, "연락처 외부 유도", "").andExpect(status().isNoContent());
		report(p3, "공고", postingId, "허위 정보", "").andExpect(status().isNoContent());
		report(p1, "공고", postingId, "허위 정보", "").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_REPORTED"));
		mvc.perform(get("/api/reports/mine").param("kind", "공고").param("targetId", postingId).cookie(p1))
				.andExpect(jsonPath("$.reported").value(true));

		// 관리자 목록 — ReportCase 모양, 시간은 ISO
		Map<String, Object> c = reportCase(admin, postingId);
		String caseId = (String) c.get("reportId");
		assertThat(c).containsEntry("kind", "공고").containsEntry("status", "OPEN").containsEntry("urgent", true)
				.containsEntry("target", "대리 랭크 구합니다").containsEntry("targetHref", "/postings/" + postingId)
				.containsEntry("owner", "Boost Club").containsEntry("ownerMeta", "구단 회원 · 미인증")
				.doesNotContainKey("action");
		assertThat(Instant.parse((String) c.get("firstAt"))).isBefore(Instant.now().plusSeconds(1));
		assertThat((List<String>) c.get("flagged")).containsExactly("외부 링크 1", "입금 요구");
		assertThat((String) JsonPath.read(c, "$.snapshot.body")).contains("선입금");
		assertThat((List<String>) JsonPath.read(c, "$.snapshot.tags")).containsExactly("오버워치 2", "프로", "탱커");
		assertThat((List<String>) JsonPath.read(c, "$.reports[*].by")).containsExactly("RpHaewol", "RpOwTank", "RpMint");
		assertThat((String) JsonPath.read(c, "$.reports[0].text")).isEqualTo("오픈채팅으로 유도합니다");
		assertThat((List<String>) JsonPath.read(c, "$.ownerStats[*].k"))
				.containsExactly("가입", "작성 공고", "이전 경고", "이전 정지");
		assertThat((String) JsonPath.read(c, "$.ownerStats[1].v")).isEqualTo("1건");

		// 경고 → 숨김(남에게 404) · 경고 1회 · 묶음 닫힘 · 처리 기록 · 주인 / 신고자 알림
		resolve(admin, caseId, "{\"action\":\"WARN\",\"ownerMessage\":\"운영정책 위반으로 비공개 처리했습니다.\",\"memo\":\"대리 광고\"}")
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/postings/" + postingId).cookie(p1)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT hidden_reason FROM postings WHERE id = ?::uuid", String.class, postingId))
				.isEqualTo("연락처 외부 유도");
		assertThat(jdbc.queryForObject(
				"SELECT warn_count FROM users WHERE email = 'report-org1@lftall.gg'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForList("""
				SELECT s.type FROM member_sanctions s JOIN users u ON u.id = s.user_id
				 WHERE u.email = 'report-org1@lftall.gg'""", String.class)).containsExactly("WARN");
		mvc.perform(get("/api/admin/reports").param("status", "CLOSED").cookie(admin))
				.andExpect(jsonPath("$[?(@.reportId == '" + caseId + "')].action").value("WARN"))
				.andExpect(jsonPath("$[?(@.reportId == '" + caseId + "')].decidedBy").value("운영자 민지"))
				.andExpect(jsonPath("$[?(@.reportId == '" + caseId + "')].decisionNote").value("대리 광고"));
		assertThat(jdbc.queryForMap("SELECT action, category, tone, target_label, link FROM audit_log WHERE target_id = ?",
				postingId)).containsEntry("action", "숨김 + 경고").containsEntry("category", "SANCTION")
				.containsEntry("tone", "suspend").containsEntry("target_label", "공고 · 대리 랭크 구합니다")
				.containsEntry("link", "reports");
		mvc.perform(get("/api/notifications").cookie(org))
				.andExpect(jsonPath("$[0].kind").value("NOTICE"))
				.andExpect(jsonPath("$[0].body").value("운영정책 위반으로 비공개 처리했습니다."))
				.andExpect(jsonPath("$[0].href").value("/postings/" + postingId));
		mvc.perform(get("/api/notifications").cookie(p2))
				.andExpect(jsonPath("$[0].kind").value("REPORT"))
				.andExpect(jsonPath("$[0].title").value(containsString("조치했어요")));
		resolve(admin, caseId, "{\"action\":\"HIDE\",\"ownerMessage\":\"x\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_DECIDED"));

		// 처리 끝 → 숨김을 풀면 같은 사람이 다른 사유로 다시 신고 가능 (새 묶음)
		mvc.perform(get("/api/reports/mine").param("kind", "공고").param("targetId", postingId).cookie(p1))
				.andExpect(jsonPath("$.reported").value(false));
		jdbc.update("UPDATE postings SET hidden_at = NULL WHERE id = ?::uuid", UUID.fromString(postingId));
		report(p1, "공고", postingId, "스팸·광고", "").andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM report_cases WHERE target_id = ?::uuid", Integer.class,
				postingId)).isEqualTo(2);
	}

	@Test
	void 정지_영구는_SUPER만_자동정지_기각() throws Exception {
		Cookie operator = admin("report-op2@lftall.gg", "서연", "OPERATOR");
		Cookie sup = admin("report-super2@lftall.gg", "총괄", "SUPER");
		Cookie bad = signupPlayer("report-bad@lftall.gg", "RpFakerReal");
		Cookie p1 = signupPlayer("report-p4@lftall.gg", "RpLolFan");
		String playerId = JsonPath.read(mvc.perform(get("/api/players/me").cookie(bad))
				.andReturn().getResponse().getContentAsString(), "$.playerId");

		// 비관리자 404
		mvc.perform(get("/api/admin/reports").cookie(p1)).andExpect(status().isNotFound());

		// 프로필 신고 → 운영자는 영구 정지 403 · 7일 정지는 됨 → 로그인 막힘
		report(p1, "프로필", playerId, "사칭 의심", "").andExpect(status().isNoContent());
		String caseId = (String) reportCase(operator, playerId).get("reportId");
		resolve(operator, caseId, "{\"action\":\"SUSPEND\",\"suspendDays\":\"PERM\",\"ownerMessage\":\"정지합니다\"}")
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUPER_ONLY"));
		resolve(operator, caseId, "{\"action\":\"SUSPEND\",\"ownerMessage\":\"정지합니다\"}")
				.andExpect(status().isBadRequest());
		resolve(operator, caseId, "{\"action\":\"SUSPEND\",\"suspendDays\":\"7\",\"ownerMessage\":\"7일 정지합니다\"}")
				.andExpect(status().isNoContent());
		Map<String, Object> u = jdbc.queryForMap(
				"SELECT status, suspended_until, warn_count FROM users WHERE email = 'report-bad@lftall.gg'");
		assertThat(u).containsEntry("status", "SUSPENDED").containsEntry("warn_count", 0);
		assertThat(((java.sql.Timestamp) u.get("suspended_until")).toInstant())
				.isAfter(Instant.now().plusSeconds(6 * 86_400));
		mvc.perform(get("/api/auth/me").cookie(bad)).andExpect(status().isUnauthorized());

		// 구단 신고 → 경고 2회였던 주인이 3회째 → 자동 7일 정지 (관리자 없이 이력)
		Cookie org = signupOrg("report-org2@lftall.gg", "T1 Academy Fake");
		String orgId = JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org))
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		jdbc.update("UPDATE users SET warn_count = 2 WHERE email = 'report-org2@lftall.gg'");
		report(p1, "구단", orgId, "구단 사칭", "").andExpect(status().isNoContent());
		resolve(operator, (String) reportCase(operator, orgId).get("reportId"),
				"{\"action\":\"WARN\",\"ownerMessage\":\"경고합니다\"}").andExpect(status().isNoContent());
		assertThat(jdbc.queryForMap("SELECT status, warn_count FROM users WHERE email = 'report-org2@lftall.gg'"))
				.containsEntry("status", "SUSPENDED").containsEntry("warn_count", 3);
		assertThat(jdbc.queryForList("""
				SELECT s.type || ':' || COALESCE(s.days, '') || ':' || (s.admin_id IS NULL)
				  FROM member_sanctions s JOIN users u ON u.id = s.user_id
				 WHERE u.email = 'report-org2@lftall.gg' ORDER BY s.created_at""", String.class))
				.containsExactly("WARN::false", "SUSPEND:7:true");

		// 다른 구단 신고 → 기각: 그대로 보임 · 신고자 알림 · SUPER 도 처리 가능
		Cookie org3 = signupOrg("report-org3@lftall.gg", "Honest Club");
		String org3Id = JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org3))
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		report(p1, "구단", org3Id, "실체 없는 구단", "").andExpect(status().isNoContent());
		String c3 = (String) reportCase(sup, org3Id).get("reportId");
		mvc.perform(post("/api/admin/reports/" + c3 + "/dismiss").cookie(sup)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"정상 구단\"}"))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/orgs/" + org3Id)).andExpect(status().isOk());
		mvc.perform(get("/api/notifications").cookie(p1))
				.andExpect(jsonPath("$[0].kind").value("REPORT"))
				.andExpect(jsonPath("$[0].title").value(containsString("운영정책 위반이 아니었어요")));
		assertThat(jdbc.queryForObject("SELECT action FROM report_cases WHERE id = ?::uuid", String.class,
				UUID.fromString(c3))).isEqualTo("DISMISS");
	}

	// ─────────── 도우미 ───────────

	private ResultActions report(Cookie who, String kind, String targetId, String reason, String text) throws Exception {
		var req = post("/api/reports").contentType(MediaType.APPLICATION_JSON).content("""
				{"kind":"%s","targetId":"%s","reason":"%s","text":"%s"}""".formatted(kind, targetId, reason, text));
		return mvc.perform(who == null ? req : req.cookie(who));
	}

	private ResultActions resolve(Cookie admin, String caseId, String body) throws Exception {
		return mvc.perform(post("/api/admin/reports/" + caseId + "/resolve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** 관리자 목록에서 이 대상의 미처리 묶음 */
	private Map<String, Object> reportCase(Cookie admin, String targetId) throws Exception {
		String list = mvc.perform(get("/api/admin/reports").param("status", "OPEN").cookie(admin))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> found = JsonPath.read(list, "$[?(@.targetId == '" + targetId + "')]");
		assertThat(found).hasSize(1);
		return found.getFirst();
	}

	private String posting(Cookie org, String title, String body) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"마스터",
						 "career":"무관","employmentType":"정규","region":"한국","deadline":"%s","always":false,
						 "discord":"boost#0001","email":"boost@lftall.gg","status":"OPEN",
						 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"%s","items":[""]}]}
						""".formatted(title, LocalDate.now().plusDays(10), body)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");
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
