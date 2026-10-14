package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.upload.FileStorage;
import com.lftall.war.WarJob;
import com.lftall.war.WarRules;
import com.lftall.war.WarService;

import jakarta.servlet.http.Cookie;

// 4-6 통합 테스트: 역제안 → 일정 변경 요청 · 동의 → 취소 요청 거절 · 철회 · 동의 (기록 · 레이팅에 안 남음) → 24시간 만료,
// 노쇼 신고 → 24시간 소명 없으면 몰수승 (레이팅 반영) · 소명하면 운영팀 판정 대기
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanWarRequestFlowTest {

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

	@Test
	void 역제안_일정_변경_취소_만료() throws Exception {
		Cookie a = signupPlayer("req-a-leader@lftall.gg", "ReqALeader");
		String clanA = approvedClan(a, "Req Alpha", "RQA", "1129384756102938011");
		Cookie b = signupPlayer("req-b-leader@lftall.gg", "ReqBLeader");
		String clanB = approvedClan(b, "Req Bravo", "RQB", "1129384756102938012");
		UUID teamA = team(clanA, "OW2");
		UUID teamB = team(clanB, "OW2");
		Instant day1 = kst(1, 20);
		Instant day2 = kst(2, 21);

		// 받은 신청에 역제안: 범위 밖(오늘 · 15일 뒤)은 400 → B 가 내일 20시로 → B 가 보낸 쪽, 답 기한 다시 계산
		UUID war = wars.create(teamA, teamB, kst(3, 20), "3판 2선승", "Saturday?", false, false, null);
		reschedule(b, war, Instant.now().plus(1, ChronoUnit.MINUTES), "today").andExpect(status().isBadRequest());
		reschedule(b, war, kst(15, 20), "too far").andExpect(status().isBadRequest());
		reschedule(a, war, day1, "mine").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("WAR_NOT_INCOMING"));
		reschedule(b, war, day1, "Sunday works better").andExpect(status().isNoContent());
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("OUTGOING"))
				.andExpect(jsonPath("$.teams[0].matches[0].when").value(day1.toString()))
				.andExpect(jsonPath("$.teams[0].matches[0].msg").value("Sunday works better"));
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("INCOMING"));
		mvc.perform(post("/api/clan-wars/" + war + "/accept").cookie(b)).andExpect(status().isConflict());
		// A 가 다시 역제안 → B 가 수락 → 잡힌 경기
		reschedule(a, war, day2, null).andExpect(status().isNoContent());
		mvc.perform(post("/api/clan-wars/" + war + "/accept").cookie(b)).andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("SCHEDULED");
		assertThat(startsAt(war)).isEqualTo(day2);

		// 일정 변경 요청: A 가 보냄 → 요청은 하나만 · 내 요청엔 답 못 함 → B 동의 → 시각 바뀜
		reschedule(a, war, day1, "Earlier please").andExpect(status().isNoContent());
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("SCHEDULED"))
				.andExpect(jsonPath("$.teams[0].matches[0].req.type").value("RESCHEDULE"))
				.andExpect(jsonPath("$.teams[0].matches[0].req.by").value("MINE"))
				.andExpect(jsonPath("$.teams[0].matches[0].req.when").value(day1.toString()))
				.andExpect(jsonPath("$.teams[0].matches[0].req.note").value("Earlier please"));
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].matches[0].req.by").value("THEIRS"))
				.andExpect(jsonPath("$.teams[0].matches[0].noShow").doesNotExist());
		cancelRequest(b, war, "일정 겹침").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("WAR_REQUEST_PENDING"));
		answer(a, war, true).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WAR_NO_REQUEST"));
		answer(b, war, true).andExpect(status().isNoContent());
		assertThat(startsAt(war)).isEqualTo(day1);
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].req").doesNotExist());

		// 취소 요청: 사유 없으면 400 → B 요청 · A 거절 → 그대로 → B 요청 · B 철회 → A 요청 · B 동의 → CANCELED
		cancelRequest(b, war, " ").andExpect(status().isBadRequest());
		cancelRequest(b, war, "일정 겹침").andExpect(status().isNoContent());
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].req.type").value("CANCEL"))
				.andExpect(jsonPath("$.teams[0].matches[0].req.by").value("THEIRS"))
				.andExpect(jsonPath("$.teams[0].matches[0].req.when").doesNotExist());
		answer(a, war, false).andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("SCHEDULED");
		cancelRequest(b, war, "인원 부족").andExpect(status().isNoContent());
		mvc.perform(delete("/api/clan-wars/" + war + "/request").cookie(a)).andExpect(status().isConflict());
		mvc.perform(delete("/api/clan-wars/" + war + "/request").cookie(b)).andExpect(status().isNoContent());
		cancelRequest(a, war, "서버 · 기술 문제").andExpect(status().isNoContent());
		answer(b, war, true).andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("CANCELED");
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches.length()").value(0))
				.andExpect(jsonPath("$.teams[0].history.length()").value(0))
				.andExpect(jsonPath("$.teams[0].rating").value(1000));
		reschedule(a, war, day1, null).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("WAR_NOT_SCHEDULED"));

		// 경기 2시간 전부터 취소 요청 불가 (일정 변경 요청은 경기 전까지 가능)
		UUID soon = wars.create(teamA, teamB, Instant.now().plus(90, ChronoUnit.MINUTES), "3판 2선승", null, false,
				true, null);
		cancelRequest(a, soon, "기타").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CANCEL_TOO_LATE"));

		// 24시간 무응답 → 화면에서 빠지고 · 답 409 · 예약 작업이 EXPIRED, 원래 일정 그대로
		reschedule(a, soon, day2, null).andExpect(status().isNoContent());
		jdbc.update("UPDATE clan_war_requests SET expires_at = now() - interval '1 minute' WHERE war_id = ?", soon);
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].matches[0].req").doesNotExist());
		answer(b, soon, true).andExpect(status().isConflict());
		job.run();
		assertThat(jdbc.queryForObject("SELECT status FROM clan_war_requests WHERE war_id = ?", String.class, soon))
			.isEqualTo("EXPIRED");
		assertThat(startsAt(soon)).isNotEqualTo(day2);
		// 만료 뒤엔 새 요청 가능
		reschedule(b, soon, day2, null).andExpect(status().isNoContent());
	}

	@Test
	void 노쇼_몰수승_소명() throws Exception {
		Cookie a = signupPlayer("ns-a-leader@lftall.gg", "NsALeader");
		String clanA = approvedClan(a, "NoShow Alpha", "NSA", "1129384756102938013");
		Cookie b = signupPlayer("ns-b-leader@lftall.gg", "NsBLeader");
		String clanB = approvedClan(b, "NoShow Bravo", "NSB", "1129384756102938014");
		UUID teamA = team(clanA, "OW2");
		UUID teamB = team(clanB, "OW2");
		String shotA = shot("ns-a-leader@lftall.gg");
		String shotB = shot("ns-b-leader@lftall.gg");

		// 경기 전 409 → 경기 시각 지남 → 스크린샷 없으면 400 · 남의 스크린샷 400 → A 가 신고 → DISPUTE (noShow)
		UUID war = wars.create(teamB, teamA, Instant.now().plus(1, ChronoUnit.HOURS), "3판 2선승", null, false, true,
				null);
		noShow(a, war, shotA).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_SHOW_NOT_ALLOWED"));
		startedAgo(war);
		mvc.perform(post("/api/clan-wars/" + war + "/no-show").cookie(a).contentType(MediaType.APPLICATION_JSON)
				.content("{\"text\":\"waited 30 min\",\"screenshots\":[]}"))
				.andExpect(status().isBadRequest());
		noShow(a, war, shotB).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		noShow(a, war, shotA).andExpect(status().isNoContent());
		assertThat(state(war)).isEqualTo("DISPUTE");
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("DISPUTE"))
				.andExpect(jsonPath("$.teams[0].matches[0].noShow").value(true))
				.andExpect(jsonPath("$.teams[0].matches[0].noShowBy").value("MINE"))
				.andExpect(jsonPath("$.teams[0].matches[0].explained").value(false));
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].matches[0].noShow").value(true))
				.andExpect(jsonPath("$.teams[0].matches[0].noShowBy").value("THEIRS"))
				.andExpect(jsonPath("$.teams[0].matches[0].explainUntil").isNotEmpty())
				.andExpect(jsonPath("$.teams[0].matches[0].explained").value(false));
		// 신고한 쪽은 소명 못 함 · 결과 입력 · 다시 신고 못 함
		explain(a, war, "not us").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("EXPLAIN_NOT_ALLOWED"));
		report(b, war, "2 : 0").andExpect(status().isConflict());
		noShow(b, war, shotB).andExpect(status().isConflict());

		// 24시간 전엔 그대로 → 소명 없이 24시간 지남 → A 몰수승 2 : 0, 레이팅 +16 · 운영팀 판정 표시 없음
		job.run();
		assertThat(state(war)).isEqualTo("DISPUTE");
		jdbc.update("UPDATE clan_war_disputes SET explain_until = now() - interval '1 minute' WHERE war_id = ?", war);
		job.run();
		assertThat(state(war)).isEqualTo("DONE");
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches.length()").value(0))
				.andExpect(jsonPath("$.teams[0].rating").value(1016))
				.andExpect(jsonPath("$.teams[0].record.w").value(1))
				.andExpect(jsonPath("$.teams[0].placementPlayed").value(1))
				.andExpect(jsonPath("$.teams[0].history[0].res").value("W"))
				.andExpect(jsonPath("$.teams[0].history[0].score").value(WarRules.forfeitScore("3판 2선승")))
				.andExpect(jsonPath("$.teams[0].history[0].judged").value(false));
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].rating").value(984))
				.andExpect(jsonPath("$.teams[0].history[0].score").value("0 : 2"));
		assertThat(jdbc.queryForObject("""
				SELECT status || ' ' || outcome || ' ' || (decided_by IS NULL) FROM clan_war_disputes WHERE war_id = ?""",
				String.class, war)).isEqualTo("DECIDED B true"); // A 팀은 대전의 b 쪽

		// 소명하면 24시간이 지나도 운영팀 판정 대기 (두 번은 못 함)
		UUID war2 = wars.create(teamA, teamB, Instant.now().plus(1, ChronoUnit.HOURS), "5판 3선승", null, false, true,
				null);
		startedAgo(war2);
		noShow(b, war2, shotB).andExpect(status().isNoContent());
		explain(a, war2, " ").andExpect(status().isBadRequest());
		explain(a, war2, "Server outage, we were in the lobby").andExpect(status().isNoContent());
		explain(a, war2, "again").andExpect(status().isConflict());
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].noShowBy").value("THEIRS"))
				.andExpect(jsonPath("$.teams[0].matches[0].explained").value(true));
		jdbc.update("UPDATE clan_war_disputes SET explain_until = now() - interval '1 minute' WHERE war_id = ?", war2);
		job.run();
		assertThat(state(war2)).isEqualTo("DISPUTE");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_war_evidence WHERE war_id = ? AND kind = 'EXPLAIN'",
				Integer.class, war2)).isEqualTo(1);

		// 경기 시각에서 24시간이 지나면 신고 못 함
		UUID war3 = wars.create(teamA, teamB, Instant.now().plus(1, ChronoUnit.HOURS), "3판 2선승", null, false,
				true, null);
		jdbc.update("UPDATE clan_wars SET starts_at = now() - interval '25 hours' WHERE id = ?", war3);
		noShow(a, war3, shotA).andExpect(status().isConflict());
	}

	// ─────────── 도우미 ───────────

	/** 한국 날짜로 n 일 뒤 hour 시 */
	private static Instant kst(int days, int hour) {
		return LocalDate.now(WarRules.KST).plusDays(days).atTime(hour, 0).atZone(WarRules.KST).toInstant();
	}

	private ResultActions reschedule(Cookie who, UUID war, Instant at, String message) throws Exception {
		String msg = message == null ? "null" : "\"" + message + "\"";
		return mvc.perform(post("/api/clan-wars/" + war + "/reschedule").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"at\":\"" + at + "\",\"message\":" + msg + "}"));
	}

	private ResultActions cancelRequest(Cookie who, UUID war, String reason) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/cancel-request").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + reason + "\"}"));
	}

	private ResultActions answer(Cookie who, UUID war, boolean accept) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/request/answer").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"accept\":" + accept + "}"));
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

	private ResultActions report(Cookie who, UUID war, String score) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/report").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"score\":\"" + score + "\"}"));
	}

	/** 직접 올린 WAR_SHOT 업로드 (파일 저장은 업로드 테스트에서 — 여기선 SQL 로) → 공개 주소 */
	private String shot(String email) {
		String key = "war/" + UUID.randomUUID() + ".png";
		jdbc.update("""
				INSERT INTO uploads (owner_user_id, purpose, storage_key, content_type, size_bytes)
				SELECT id, 'WAR_SHOT', ?, 'image/png', 100 FROM users WHERE email = ?""", key, email);
		return storage.publicUrl(key);
	}

	private void startedAgo(UUID war) {
		jdbc.update("UPDATE clan_wars SET starts_at = now() - interval '1 hour' WHERE id = ?", war);
	}

	private String state(UUID war) {
		return jdbc.queryForObject("SELECT state FROM clan_wars WHERE id = ?", String.class, war);
	}

	private Instant startsAt(UUID war) {
		return jdbc.queryForObject("SELECT starts_at FROM clan_wars WHERE id = ?", java.time.OffsetDateTime.class, war)
			.toInstant();
	}

	private UUID team(String clanId, String game) {
		return jdbc.queryForObject("SELECT id FROM clan_teams WHERE clan_id = ?::uuid AND game = ?", UUID.class,
				clanId, game);
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"},{"game":"VAL","server":"KR"}],
						 "intro":"war test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", clanId);
		return clanId;
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
