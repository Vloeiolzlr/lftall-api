package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import com.lftall.upload.FileStorage;
import com.lftall.war.WarJob;
import com.lftall.war.WarService;

import jakarta.servlet.http.Cookie;

// 6-4 통합 테스트: 결과 불일치 → 관리자 목록(ClanWarDispute 모양 · 자동 메모) → A 판정(이긴 팀이 넣은 스코어 · 레이팅 · judged ·
// 처리 기록 · 양쪽 알림) · 409 / 둘 다 패배 입력 → 스코어 없으면 400 → 무효(CANCELED) / 노쇼 → 소명 전 몰수 판정 · 소명 뒤 기각 · 비관리자 404
// 관리자를 만들어서 "관리자 없음" 테스트와 섞이지 않게 따로 DB 를 씀 (6-3 ReportFlowTest 와 같은 방식)
@SpringBootTest(properties = "lftall.test.db=dispute")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DisputeFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	WarService wars;

	@Autowired
	WarJob job;

	@Autowired
	FileStorage storage;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 결과_불일치_판정_무효() throws Exception {
		Cookie admin = admin("dispute-op1@lftall.gg", "민지", "OPERATOR");
		Cookie a = signupPlayer("dp-a-leader@lftall.gg", "DpALeader");
		UUID teamA = team(approvedClan(a, "Dispute Alpha", "DPA", "1229384756102938011"));
		Cookie b = signupPlayer("dp-b-leader@lftall.gg", "DpBLeader");
		UUID teamB = team(approvedClan(b, "Dispute Bravo", "DPB", "1229384756102938012"));

		// 두 팀 모두 자기 팀 승리로 입력 → 분쟁
		UUID war = started(teamA, teamB, "5판 3선승");
		report(a, war, "3 : 1").andExpect(status().isNoContent());
		report(b, war, "3 : 2").andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("DISPUTE");

		// 비관리자 404 · 잘못된 status 400
		mvc.perform(get("/api/admin/clan-war-disputes").cookie(a)).andExpect(status().isNotFound());
		mvc.perform(get("/api/admin/clan-war-disputes").param("status", "DONE").cookie(admin))
				.andExpect(status().isBadRequest());

		// 목록 — ClanWarDispute 모양, 시각은 ISO, 메모는 서버가 만듦
		Map<String, Object> d = dispute(admin, "OPEN", "DPA");
		String id = (String) d.get("id");
		assertThat(d).containsEntry("kind", "MISMATCH").containsEntry("status", "OPEN")
				.containsEntry("game", "오버워치 2").containsEntry("format", "5판 3선승")
				.doesNotContainKey("promo").doesNotContainKey("decision");
		assertThat(Instant.parse((String) d.get("when"))).isBefore(Instant.now());
		assertThat(Instant.parse((String) d.get("opened"))).isBefore(Instant.now().plusSeconds(1));
		assertThat((String) JsonPath.read(d, "$.a.name")).isEqualTo("Dispute Alpha");
		assertThat((String) JsonPath.read(d, "$.a.meta")).isEqualTo("배치 중");
		assertThat((Integer) JsonPath.read(d, "$.a.rating")).isEqualTo(1000);
		assertThat((String) JsonPath.read(d, "$.a.score")).isEqualTo("3 : 1");
		assertThat((String) JsonPath.read(d, "$.b.score")).isEqualTo("3 : 2");
		assertThat(Instant.parse(JsonPath.read(d, "$.b.at"))).isBefore(Instant.now().plusSeconds(1));
		assertThat((List<String>) JsonPath.read(d, "$.notes[*][2]")).containsExactly(
				"두 팀 모두 자기 팀 승리로 입력했어요", "스크린샷 DPA 0장 · DPB 0장", "두 팀 이전 대전 0회 · 분쟁 이력 0회");

		// 실패: 없는 결과 400 · 진 팀 기준 스코어 400 · 사유 짧음 400 · 없는 분쟁 404
		decide(admin, id, "X", null, "check").andExpect(status().isBadRequest());
		decide(admin, id, "A", "1 : 3", "check").andExpect(status().isBadRequest());
		decide(admin, id, "A", null, "x").andExpect(status().isBadRequest());
		decide(admin, UUID.randomUUID().toString(), "A", null, "check").andExpect(status().isNotFound());
		decide(a, id, "A", null, "check").andExpect(status().isNotFound());

		// A 승 — 스코어 비우면 A 가 넣은 3 : 1 → 확정 · 레이팅 · 판정 표시 · 처리 기록 · 양쪽 알림
		decide(admin, id, "A", null, "DPA final screen verified").andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("DONE");
		assertThat(jdbc.queryForObject("SELECT final_score FROM clan_wars WHERE id = ?", String.class, war))
				.isEqualTo("3 : 1");
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].rating").value(1016))
				.andExpect(jsonPath("$.teams[0].history[0].res").value("W"))
				.andExpect(jsonPath("$.teams[0].history[0].judged").value(true));
		mvc.perform(get("/api/clan-wars/me").cookie(b)).andExpect(jsonPath("$.teams[0].rating").value(984));
		mvc.perform(get("/api/notifications").cookie(b))
				.andExpect(jsonPath("$[0].kind").value("WAR"))
				.andExpect(jsonPath("$[0].title").value(containsString("운영팀이 판정했어요")))
				.andExpect(jsonPath("$[0].body").value(containsString("우리 기준 1 : 3 패")))
				.andExpect(jsonPath("$[0].body").value(containsString("DPA final screen verified")));
		assertThat(jdbc.queryForMap("SELECT action, category, tone, target_label, note FROM audit_log WHERE target_id = ?",
				war.toString()))
				.containsEntry("action", "분쟁 판정 · DPA 3 : 1 승").containsEntry("category", "REVIEW")
				.containsEntry("tone", "approve").containsEntry("target_label", "클랜대전 · [DPA] vs [DPB]")
				.containsEntry("note", "DPA final screen verified");
		decide(admin, id, "B", null, "again").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_DECIDED"));
		Map<String, Object> done = dispute(admin, "DECIDED", "DPA");
		assertThat(done).containsEntry("decision", "운영자 민지 · DPA 3 : 1 승 · DPA final screen verified");
		assertThat(Instant.parse((String) done.get("decidedAt"))).isBefore(Instant.now().plusSeconds(1));

		// 두 팀 모두 패배로 입력 → B 승인데 B 가 이긴 스코어를 안 넣었으니 400 SCORE_REQUIRED → 무효 = 취소, 레이팅 그대로
		UUID war2 = started(teamA, teamB, "3판 2선승");
		report(a, war2, "1 : 2").andExpect(status().isNoContent());
		report(b, war2, "0 : 2").andExpect(status().isNoContent());
		Map<String, Object> d2 = dispute(admin, "OPEN", "DPA");
		assertThat((String) JsonPath.read(d2, "$.notes[0][2]")).isEqualTo("두 팀 모두 패배로 입력했어요");
		assertThat((String) JsonPath.read(d2, "$.notes[2][2]")).isEqualTo("두 팀 이전 대전 1회 · 분쟁 이력 1회");
		String id2 = (String) d2.get("id");
		decide(admin, id2, "B", null, "check").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("SCORE_REQUIRED"));
		decide(admin, id2, "VOID", null, "Both sides wrong, replay").andExpect(status().isNoContent());
		assertThat(state(war2)).isEqualTo("CANCELED");
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].rating").value(1016))
				.andExpect(jsonPath("$.teams[0].matches.length()").value(0))
				.andExpect(jsonPath("$.teams[0].history.length()").value(1));
		mvc.perform(get("/api/notifications").cookie(a))
				.andExpect(jsonPath("$[0].title").value(containsString("무효로 판정했어요")));
		assertThat(dispute(admin, "DECIDED", "DPA")).containsEntry("decision", "운영자 민지 · 무효 · Both sides wrong, replay");
	}

	@Test
	void 노쇼_몰수_판정_기각() throws Exception {
		Cookie admin = admin("dispute-op2@lftall.gg", "서연", "OPERATOR");
		Cookie a = signupPlayer("dn-a-leader@lftall.gg", "DnALeader");
		UUID teamA = team(approvedClan(a, "NoShow Charlie", "DNC", "1229384756102938021"));
		Cookie b = signupPlayer("dn-b-leader@lftall.gg", "DnBLeader");
		UUID teamB = team(approvedClan(b, "NoShow Delta", "DND", "1229384756102938022"));

		// 경기의 b 쪽(DNC)이 노쇼 신고 → 화면 a = 신고한 팀 · 소명 전 메모
		UUID war = started(teamB, teamA, "3판 2선승");
		noShow(a, war, shot("dn-a-leader@lftall.gg")).andExpect(status().isNoContent());
		Map<String, Object> d = dispute(admin, "OPEN", "DNC");
		assertThat(d).containsEntry("kind", "NOSHOW");
		assertThat((String) JsonPath.read(d, "$.a.score")).isEqualTo("노쇼 신고");
		assertThat((String) JsonPath.read(d, "$.a.memo")).isEqualTo("waited 30 min");
		assertThat((List<String>) JsonPath.read(d, "$.a.shots")).hasSize(1);
		assertThat((String) JsonPath.read(d, "$.b.tag")).isEqualTo("DND");
		assertThat((String) JsonPath.read(d, "$.b.score")).isEqualTo("응답 없음");
		assertThat((String) JsonPath.read(d, "$.b.at")).isEmpty();
		assertThat((List<String>) JsonPath.read(d, "$.notes[*][2]")).contains(
				"24시간 안에 소명이 없으면 자동으로 몰수승 처리돼요", "DND 최근 30일 노쇼 신고 0건");

		// 24시간 전이라도 판정 가능 — A(신고한 팀) 몰수승 2 : 0, score 는 무시. 그 뒤 자동 몰수 작업은 건너뜀
		decide(admin, (String) d.get("id"), "A", "2 : 1", "Lobby screenshots verified").andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("DONE");
		assertThat(jdbc.queryForObject("SELECT outcome || ' ' || score || ' ' || (decided_by IS NOT NULL) FROM clan_war_disputes WHERE war_id = ?",
				String.class, war)).isEqualTo("B 0 : 2 true"); // 신고한 DNC 는 경기의 b 쪽
		jdbc.update("UPDATE clan_war_disputes SET explain_until = now() - interval '1 minute' WHERE war_id = ?", war);
		job.run();
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].rating").value(1016))
				.andExpect(jsonPath("$.teams[0].history[0].score").value("2 : 0"))
				.andExpect(jsonPath("$.teams[0].history[0].judged").value(true));
		mvc.perform(get("/api/notifications").cookie(b))
				.andExpect(jsonPath("$[0].body").value(containsString("노쇼 몰수")));
		assertThat(dispute(admin, "DECIDED", "DNC"))
				.containsEntry("decision", "운영자 서연 · DNC 2 : 0 몰수승 · Lobby screenshots verified");

		// 소명이 들어온 노쇼 → 기각(VOID) = 경기 취소, 신고한 팀에도 "기각" 알림
		UUID war2 = started(teamA, teamB, "5판 3선승");
		noShow(b, war2, shot("dn-b-leader@lftall.gg")).andExpect(status().isNoContent());
		explain(a, war2, "We were in the lobby").andExpect(status().isNoContent());
		Map<String, Object> d2 = dispute(admin, "OPEN", "DND");
		assertThat((String) JsonPath.read(d2, "$.b.score")).isEqualTo("소명");
		assertThat((String) JsonPath.read(d2, "$.b.memo")).isEqualTo("We were in the lobby");
		assertThat((List<String>) JsonPath.read(d2, "$.notes[*][2]")).contains("소명이 들어왔어요",
				"DNC 최근 30일 노쇼 신고 0건");
		decide(admin, (String) d2.get("id"), "VOID", null, "Both teams were online").andExpect(status().isNoContent());
		assertThat(state(war2)).isEqualTo("CANCELED");
		mvc.perform(get("/api/notifications").cookie(b))
				.andExpect(jsonPath("$[0].title").value(containsString("노쇼 신고가 기각됐어요")));
		assertThat(dispute(admin, "DECIDED", "DND"))
				.containsEntry("decision", "운영자 서연 · 노쇼 기각 · Both teams were online");
	}

	// ─────────── 도우미 ───────────

	/** 관리자 목록에서 화면 a 팀 태그로 한 건 (같은 상태에 여럿이면 가장 최근) */
	private Map<String, Object> dispute(Cookie admin, String status, String aTag) throws Exception {
		String list = mvc.perform(get("/api/admin/clan-war-disputes").param("status", status).cookie(admin))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		List<Map<String, Object>> found = JsonPath.read(list, "$[?(@.a.tag == '" + aTag + "')]");
		assertThat(found).isNotEmpty();
		return "OPEN".equals(status) ? found.getLast() : found.getFirst();
	}

	private ResultActions decide(Cookie who, String id, String outcome, String score, String reason) throws Exception {
		String s = score == null ? "null" : "\"" + score + "\"";
		return mvc.perform(post("/api/admin/clan-war-disputes/" + id + "/decide").cookie(who)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"outcome\":\"" + outcome + "\",\"score\":" + s + ",\"reason\":\"" + reason + "\"}"));
	}

	/** 잡힌 경기를 만들고 경기 시각을 1시간 전으로 */
	private UUID started(UUID teamA, UUID teamB, String format) {
		UUID war = wars.create(teamA, teamB, Instant.now().plus(1, ChronoUnit.HOURS), format, null, false, true, null);
		jdbc.update("UPDATE clan_wars SET starts_at = now() - interval '1 hour' WHERE id = ?", war);
		return war;
	}

	private ResultActions report(Cookie who, UUID war, String score) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/report").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"score\":\"" + score + "\"}"));
	}

	private ResultActions noShow(Cookie who, UUID war, String shot) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/no-show").cookie(who)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"text\":\"waited 30 min\",\"screenshots\":[\"" + shot + "\"]}"));
	}

	private ResultActions explain(Cookie who, UUID war, String text) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/no-show/explain").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"" + text + "\",\"screenshots\":[]}"));
	}

	/** 직접 올린 WAR_SHOT 업로드 (SQL 로) → 공개 주소 */
	private String shot(String email) {
		String key = "war/" + UUID.randomUUID() + ".png";
		jdbc.update("""
				INSERT INTO uploads (owner_user_id, purpose, storage_key, content_type, size_bytes)
				SELECT id, 'WAR_SHOT', ?, 'image/png', 100 FROM users WHERE email = ?""", key, email);
		return storage.publicUrl(key);
	}

	private String state(UUID war) {
		return jdbc.queryForObject("SELECT state FROM clan_wars WHERE id = ?", String.class, war);
	}

	private UUID team(String clanId) {
		return jdbc.queryForObject("SELECT id FROM clan_teams WHERE clan_id = ?::uuid AND game = 'OW2'", UUID.class,
				clanId);
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"}],
						 "intro":"dispute test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", clanId);
		return clanId;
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

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
