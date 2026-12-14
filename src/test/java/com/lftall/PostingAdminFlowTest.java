package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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

// 6-6 통합 테스트: 공고 목록 (AdminPosting 모양 · 미처리 신고 · 마감일 지남) → 숨기기 + 신고 함께 처리 → 숨긴 채 마감 →
// 숨김 해제 (숨기기 전 상태) · 이력 / 삭제는 SUPER 만 (지원 · 신고 묶음 정리 · 처리 기록) · 비관리자 404
// 관리자를 만들어서 다른 테스트("관리자 없음")와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = "lftall.test.db=posting-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PostingAdminFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 목록_숨기기_마감_해제() throws Exception {
		Cookie operator = admin("padm-op1@lftall.gg", "민지", "OPERATOR");
		Cookie org = signupOrg("padm-org1@lftall.gg", "Pa Boost");
		String postingId = create(org, "Pa 대리 랭크 구합니다");
		Cookie p1 = signupPlayer("padm-p1@lftall.gg", "PaHaewol");
		Cookie p2 = signupPlayer("padm-p2@lftall.gg", "PaMint");
		report(p1, postingId, "연락처 외부 유도");
		report(p2, postingId, "허위 정보");
		apply(postingId, "padm-p1@lftall.gg");

		// 비관리자 404 · 잘못된 필터 400
		mvc.perform(get("/api/admin/postings").cookie(p1)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/postings").param("status", "DRAFT").cookie(operator))
				.andExpect(status().isBadRequest());

		// 목록 — AdminPosting 모양, 라벨 · ISO · 미처리 신고
		Map<String, Object> p = posting(operator, "Pa 대리");
		assertThat(p).containsEntry("postingId", postingId).containsEntry("org", "Pa Boost")
				.containsEntry("verified", false).containsEntry("level", "PRO").containsEntry("game", "오버워치 2")
				.containsEntry("position", "탱커").containsEntry("region", "한국").containsEntry("status", "OPEN")
				.containsEntry("deadline", LocalDate.now().plusDays(10).toString()).containsEntry("views", 0)
				.containsEntry("applies", 1).containsEntry("openReports", 2)
				.containsEntry("reportReason", "연락처 외부 유도 · 허위 정보")
				.containsEntry("body", "오픈채팅으로 연락 주세요\n· 선입금 할인")
				.containsEntry("contact", "디스코드 boost#0001 · 이메일 boost@lftall.gg")
				.containsKey("reportId").doesNotContainKey("hidden").doesNotContainKey("prevStatus")
				.doesNotContainKey("overdue");
		assertThat(Instant.parse((String) p.get("createdAt"))).isBefore(Instant.now().plusSeconds(1));
		assertThat((List<?>) p.get("history")).isEmpty();

		// 숨기기 + 신고 함께 처리 → 공개 404 · 묶음 HIDE · 신고자 · 구단 알림 · 또 숨기기 409
		hide(operator, postingId, true).andExpect(status().isNoContent());
		hide(operator, postingId, true).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_HIDDEN"));
		mvc.perform(get("/api/postings/" + postingId).cookie(p1)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForMap("SELECT status, action FROM report_cases WHERE target_id = ?::uuid",
				UUID.fromString(postingId))).containsEntry("status", "CLOSED").containsEntry("action", "HIDE");
		assertThat(lastTitle("padm-p2@lftall.gg")).contains("검토해 조치했어요");
		assertThat(lastTitle("padm-org1@lftall.gg")).isEqualTo("「Pa 대리 랭크 구합니다」 공고가 비공개 처리됐어요");
		p = posting(operator, "Pa 대리");
		assertThat(p).containsEntry("status", "HIDDEN").containsEntry("prevStatus", "OPEN")
				.containsEntry("openReports", 0).doesNotContainKey("reportId");
		assertThat((String) JsonPath.read(p, "$.hidden.by")).isEqualTo("운영자 민지");
		assertThat((String) JsonPath.read(p, "$.hidden.reason")).isEqualTo("연락처 외부 유도");
		assertThat((String) JsonPath.read(p, "$.history[0].note")).isEqualTo("연락처 외부 유도 · 신고 2건 함께 처리 · 반복");
		String hiddenList = mvc.perform(get("/api/admin/postings").param("status", "hidden").param("q", "Pa Boost")
				.cookie(operator)).andReturn().getResponse().getContentAsString();
		assertThat((List<String>) JsonPath.read(hiddenList, "$[*].postingId")).containsExactly(postingId);

		// 숨긴 채 마감 → 해제하면 숨기기 전이 아니라 지금 상태(CLOSED) · 또 해제 409 · 또 마감 409
		close(operator, postingId).andExpect(status().isNoContent());
		close(operator, postingId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_CLOSED"));
		unhide(operator, postingId).andExpect(status().isNoContent());
		unhide(operator, postingId).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_HIDDEN"));
		p = posting(operator, "Pa 대리");
		assertThat(p).containsEntry("status", "CLOSED").doesNotContainKey("hidden");
		assertThat((List<String>) JsonPath.read(p, "$.history[*].action")).containsExactly("숨김 해제", "강제 마감", "숨김");
		assertThat((List<String>) JsonPath.read(p, "$.history[*].tone")).containsExactly("release", "close", "hide");
		assertThat(lastTitle("padm-org1@lftall.gg")).isEqualTo("「Pa 대리 랭크 구합니다」 공고가 다시 공개됐어요");

		// 관리자가 마감한 공고도 구단이 다시 열 수 있음
		mvc.perform(patch("/api/postings/" + postingId + "/reopen").cookie(org)).andExpect(status().isNoContent());
		assertThat(posting(operator, "Pa 대리")).containsEntry("status", "OPEN");
	}

	@Test
	void 삭제는_SUPER만_마감일지남() throws Exception {
		Cookie operator = admin("padm-op2@lftall.gg", "서연", "OPERATOR");
		Cookie sup = admin("padm-super2@lftall.gg", "준호", "SUPER");
		Cookie org = signupOrg("padm-org2@lftall.gg", "Pa Delete");
		String postingId = create(org, "Pa 삭제될 공고");
		String overdueId = create(org, "Pa 마감일 지남");
		Cookie p3 = signupPlayer("padm-p3@lftall.gg", "PaNight");
		report(p3, postingId, "스팸·광고");
		apply(postingId, "padm-p3@lftall.gg");

		// 마감일이 지났는데 아직 OPEN → overdue
		jdbc.update("UPDATE postings SET closes_at = now() - interval '1 minute' WHERE id = ?::uuid",
				UUID.fromString(overdueId));
		assertThat(posting(operator, "Pa 마감일")).containsEntry("status", "OPEN").containsEntry("overdue", true);

		// 없는 공고 404 · 운영자 403 · 사유 없음 400
		hide(operator, UUID.randomUUID().toString(), false).andExpect(status().isNotFound());
		delete(operator, postingId, "허위 공고").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("SUPER_ONLY"));
		delete(sup, postingId, " ").andExpect(status().isBadRequest());

		// SUPER 삭제 → 공고 · 지원 삭제, 미처리 신고 묶음 HIDE, 처리 기록엔 제목 · 사유, 구단 알림 · 또 삭제 404
		delete(sup, postingId, "허위 공고").andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM postings WHERE id = ?::uuid", Long.class,
				UUID.fromString(postingId))).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE posting_id = ?::uuid", Long.class,
				UUID.fromString(postingId))).isZero();
		assertThat(jdbc.queryForObject("SELECT action FROM report_cases WHERE target_id = ?::uuid", String.class,
				UUID.fromString(postingId))).isEqualTo("HIDE");
		assertThat(jdbc.queryForMap("""
				SELECT action, category, target_label, note, link FROM audit_log WHERE target_id = ?""", postingId))
				.containsEntry("action", "삭제").containsEntry("category", "IRREVERSIBLE")
				.containsEntry("target_label", "공고 · Pa 삭제될 공고").containsEntry("note", "허위 공고")
				.containsEntry("link", "postings");
		assertThat(lastTitle("padm-org2@lftall.gg")).isEqualTo("「Pa 삭제될 공고」 공고가 삭제됐어요");
		delete(sup, postingId, "허위 공고").andExpect(status().isNotFound());
	}

	// ─────────── 도우미 ───────────

	private ResultActions hide(Cookie admin, String id, boolean resolveReports) throws Exception {
		return mvc.perform(post("/api/admin/postings/" + id + "/hide").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"reason":"연락처 외부 유도","message":"비공개 처리되었습니다.","memo":"반복","resolveReports":%s}
						""".formatted(resolveReports)));
	}

	private ResultActions unhide(Cookie admin, String id) throws Exception {
		return mvc.perform(post("/api/admin/postings/" + id + "/unhide").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"수정 확인\"}"));
	}

	private ResultActions close(Cookie admin, String id) throws Exception {
		return mvc.perform(post("/api/admin/postings/" + id + "/close").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"마감 처리되었습니다.\",\"memo\":\"\"}"));
	}

	private ResultActions delete(Cookie admin, String id, String memo) throws Exception {
		return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
				.delete("/api/admin/postings/" + id).cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"" + memo + "\"}"));
	}

	/** 검색 → 한 건 */
	private Map<String, Object> posting(Cookie admin, String q) throws Exception {
		String list = mvc.perform(get("/api/admin/postings").param("q", q).cookie(admin))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> found = JsonPath.read(list, "$");
		assertThat(found).hasSize(1);
		return found.getFirst();
	}

	private void report(Cookie who, String postingId, String reason) throws Exception {
		mvc.perform(post("/api/reports").cookie(who).contentType(MediaType.APPLICATION_JSON).content("""
				{"kind":"공고","targetId":"%s","reason":"%s","text":""}""".formatted(postingId, reason)))
				.andExpect(status().isNoContent());
	}

	/** 지원 한 건 (지원 흐름은 2-5 테스트에서 봄) */
	private void apply(String postingId, String playerEmail) {
		jdbc.update("""
				INSERT INTO applications (posting_id, player_user_id, snapshot)
				SELECT ?::uuid, id, '{}'::jsonb FROM users WHERE email = ?""", UUID.fromString(postingId), playerEmail);
	}

	private String lastTitle(String email) {
		return jdbc.queryForObject("""
				SELECT n.title FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = ? ORDER BY n.created_at DESC, n.id DESC LIMIT 1""", String.class, email);
	}

	private String create(Cookie org, String title) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"마스터",
						 "career":"무관","employmentType":"정규","region":"한국","deadline":"%s","always":false,
						 "discord":"boost#0001","email":"boost@lftall.gg","status":"OPEN",
						 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"오픈채팅으로 연락 주세요","items":[""]},
						           {"id":2,"kind":"list","heading":"혜택","body":"","items":["선입금 할인"]}]}
						""".formatted(title, LocalDate.now().plusDays(10))))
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
