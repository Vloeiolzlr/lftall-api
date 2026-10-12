package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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
import com.lftall.war.WarJob;
import com.lftall.war.WarService;

import jakarta.servlet.http.Cookie;

// 4-5 통합 테스트: 서비스로 만든 대전 신청 → 받은 팀 수락 → 출전 명단 → 양쪽 결과 입력 → 확정 (레이팅 · 전적 · 경기 수)
// → 배치 5경기 끝나면 리그 배정 → 리그보다 높은 명단 거절.
// 거절 흐름: 보낸 신청 취소 · 받은 신청 거절 · 48시간 무응답 취소 · 결과 불일치 분쟁 · 한쪽 입력 48시간 뒤 확정 · 권한
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanWarFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	WarService wars;

	@Autowired
	WarJob job;

	@Test
	void 수락_명단_결과_확정_배치_리그() throws Exception {
		Cookie a = signupPlayer("war-a-leader@lftall.gg", "WarALeader");
		String clanA = approvedClan(a, "War Alpha", "WRA", "1129384756102938001");
		Cookie b = signupPlayer("war-b-leader@lftall.gg", "WarBLeader");
		String clanB = approvedClan(b, "War Bravo", "WRB", "1129384756102938002");
		Cookie bMember = signupPlayer("war-b-member@lftall.gg", "WarBMember");
		addToTeam(clanB, "war-b-member@lftall.gg", "OW2", "딜러", "골드");
		Cookie outsider = signupPlayer("war-outsider@lftall.gg", "WarOutsider");

		// A 오버워치 팀 명단: 탱 다이아(클랜장) · 딜 다이아 · 딜 마스터 · 힐 다이아 · 힐 플래 · 탱 그마 · 딜 챔피언
		setRoster(clanA, "war-a-leader@lftall.gg", "OW2", "탱커", "다이아몬드");
		String[][] roster = { { "WarA1", "딜러", "다이아몬드" }, { "WarA2", "딜러", "마스터" }, { "WarA3", "힐러", "다이아몬드" },
				{ "WarA4", "힐러", "플래티넘" }, { "WarA5", "탱커", "그랜드마스터" }, { "WarA6", "딜러", "챔피언" } };
		for (String[] r : roster) {
			String email = r[0].toLowerCase() + "@lftall.gg";
			signupPlayer(email, r[0]);
			addToTeam(clanA, email, "OW2", r[1], r[2]);
		}
		UUID teamA = team(clanA, "OW2");
		UUID teamB = team(clanB, "OW2");

		// 신청 (서비스 안쪽) → 보낸 쪽 OUTGOING · 받은 쪽 INCOMING
		UUID war = wars.create(teamA, teamB, Instant.now().plus(2, ChronoUnit.HOURS), "5판 3선승", "Friday night?",
				false, false, null);
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.clan.tag").value("WRA"))
				.andExpect(jsonPath("$.teams[0].game").value("오버워치 2"))
				.andExpect(jsonPath("$.teams[0].league").doesNotExist())
				.andExpect(jsonPath("$.teams[0].placementPlayed").value(0))
				.andExpect(jsonPath("$.teams[0].rating").value(1000))
				.andExpect(jsonPath("$.teams[0].rank").value(0))
				.andExpect(jsonPath("$.teams[0].record.w").value(0))
				.andExpect(jsonPath("$.teams[0].need.탱커").value(1))
				.andExpect(jsonPath("$.teams[0].leagues[1][0]").value("플래티넘"))
				.andExpect(jsonPath("$.teams[0].roster.length()").value(7))
				.andExpect(jsonPath("$.teams[0].opponents.length()").value(0))
				.andExpect(jsonPath("$.teams[0].matches[0].id").value(war.toString()))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("OUTGOING"))
				.andExpect(jsonPath("$.teams[0].matches[0].tag").value("WRB"))
				.andExpect(jsonPath("$.teams[0].matches[0].when").value(endsWith("Z")))
				.andExpect(jsonPath("$.teams[0].matches[0].msg").value("Friday night?"))
				.andExpect(jsonPath("$.teams[0].matches[0].lineup").isEmpty())
				.andExpect(jsonPath("$.teams[1].game").value("발로란트"));
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("INCOMING"));
		mvc.perform(get("/api/clan-wars/me").cookie(outsider)).andExpect(status().isNotFound());
		mvc.perform(get("/api/clan-wars/me")).andExpect(status().isUnauthorized());

		// 수락: 보낸 쪽 409 · 받은 클랜의 일반 클랜원 403 · 남 404 → 받은 클랜장 204
		mvc.perform(post("/api/clan-wars/" + war + "/accept").cookie(a)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("WAR_NOT_INCOMING"));
		mvc.perform(post("/api/clan-wars/" + war + "/accept").cookie(bMember)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));
		mvc.perform(post("/api/clan-wars/" + war + "/accept").cookie(outsider)).andExpect(status().isNotFound());
		mvc.perform(post("/api/clan-wars/" + war + "/accept").cookie(b)).andExpect(status().isNoContent());
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("SCHEDULED"));

		// 출전 명단: 힐러 부족 · 명단에 없는 선수 · 교체 3명은 400 → 탱 2 (한 명 교체)
		lineup(a, war, "WarALeader", "WarA1", "WarA2", "WarA3", "WarA5").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("LINEUP_INVALID"));
		lineup(a, war, "WarALeader", "WarA1", "WarA2", "WarA3", "WarBMember").andExpect(status().isBadRequest());
		lineup(a, war, "WarALeader", "WarA1", "WarA2", "WarA3", "WarA4", "WarA5", "WarA6", "WarALeader")
				.andExpect(status().isBadRequest());
		lineup(a, war, "WarA5", "WarALeader", "WarA1", "WarA2", "WarA3", "WarA4").andExpect(status().isNoContent());
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].lineup.length()").value(6))
				.andExpect(jsonPath("$.teams[0].matches[0].lineup[0]").value("WarA5"))
				.andExpect(jsonPath("$.teams[0].matches[0].lineup[5]").value("WarALeader"));
		// 주전 = 포지션마다 먼저 온 사람 (WarA5 탱) → 다시 저장해서 클랜장을 주전으로
		lineup(a, war, "WarALeader", "WarA1", "WarA2", "WarA3", "WarA4", "WarA5").andExpect(status().isNoContent());

		// 결과: 경기 전 409 → 경기 시각 지남 (REPORT) → A 3:2 (WAITING) · B 는 CONFIRM
		report(a, war, "3 : 2").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WAR_NOT_STARTED"));
		startedAgo(war);
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("REPORT"));
		lineup(a, war, "WarALeader", "WarA1", "WarA2", "WarA3", "WarA4").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("LINEUP_LOCKED"));
		report(a, war, "2 : 0").andExpect(status().isBadRequest());
		report(a, war, "3:1").andExpect(status().isNoContent());
		report(a, war, "3:2").andExpect(status().isNoContent()); // 상대가 넣기 전엔 고칠 수 있음
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("WAITING"))
				.andExpect(jsonPath("$.teams[0].matches[0].ourReport").value("3 : 2"));
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].matches[0].state").value("CONFIRM"))
				.andExpect(jsonPath("$.teams[0].matches[0].theirReport").value("3 : 2"));

		// B 가 같은 결과 (우리 기준 2:3) → 확정: 1000 vs 1000 → ±16
		report(b, war, "2 : 3").andExpect(status().isNoContent());
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].matches.length()").value(0))
				.andExpect(jsonPath("$.teams[0].rating").value(1016))
				.andExpect(jsonPath("$.teams[0].record.w").value(1))
				.andExpect(jsonPath("$.teams[0].placementPlayed").value(1))
				.andExpect(jsonPath("$.teams[0].history[0].res").value("W"))
				.andExpect(jsonPath("$.teams[0].history[0].tag").value("WRB"))
				.andExpect(jsonPath("$.teams[0].history[0].score").value("3 : 2"))
				.andExpect(jsonPath("$.teams[0].history[0].delta").value(16))
				.andExpect(jsonPath("$.teams[0].history[0].date").value(endsWith("Z")))
				.andExpect(jsonPath("$.teams[0].history[0].judged").value(false));
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[0].rating").value(984))
				.andExpect(jsonPath("$.teams[0].record.l").value(1))
				.andExpect(jsonPath("$.teams[0].history[0].score").value("2 : 3"));
		assertThat(jdbc.queryForObject("""
				SELECT tm.matches FROM clan_team_members tm JOIN users u ON u.id = tm.user_id
				WHERE u.email = 'wara5@lftall.gg'""", Integer.class)).isEqualTo(1);

		// 배치 4경기 더 (A 는 명단 없이) → 5경기째에 리그 배정: A = 첫 경기 주전 평균 (3,3,4,3,1 → 3 다이아몬드)
		for (int i = 0; i < 4; i++) {
			UUID w = wars.create(teamA, teamB, Instant.now().plus(1, ChronoUnit.HOURS), "3판 2선승", null, false, true,
					null);
			startedAgo(w);
			report(a, w, "2 : 1").andExpect(status().isNoContent());
			report(b, w, "1 : 2").andExpect(status().isNoContent());
		}
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[0].league").value("다이아몬드"))
				.andExpect(jsonPath("$.teams[0].placementPlayed").value(5))
				.andExpect(jsonPath("$.teams[0].record.w").value(5))
				.andExpect(jsonPath("$.teams[0].rank").value(1))
				.andExpect(jsonPath("$.teams[0].history.length()").value(5));
		// B 는 명단이 없어서 팀 명단 평균 (클랜장 '' 제외, 골드 1명 → 골드)
		mvc.perform(get("/api/clan-wars/me").cookie(b)).andExpect(jsonPath("$.teams[0].league").value("골드"));
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM clan_team_league_changes WHERE cause = 'PLACEMENT' AND team_id IN (?, ?)",
				Integer.class, teamA, teamB)).isEqualTo(2);

		// 리그가 골드면 주전 평균 다이아몬드(3)는 2칸 넘게 높음 → 400
		jdbc.update("UPDATE clan_teams SET league = '골드' WHERE id = ?", teamA);
		UUID next = wars.create(teamB, teamA, Instant.now().plus(3, ChronoUnit.HOURS), "5판 3선승", null, false, true,
				null);
		lineup(a, next, "WarALeader", "WarA1", "WarA2", "WarA3", "WarA4").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("LINEUP_TIER_TOO_HIGH"));
	}

	@Test
	void 취소_거절_만료_분쟁_자동_확정() throws Exception {
		Cookie a = signupPlayer("war-c-leader@lftall.gg", "WarCLeader");
		String clanA = approvedClan(a, "War Charlie", "WRC", "1129384756102938003");
		Cookie b = signupPlayer("war-d-leader@lftall.gg", "WarDLeader");
		String clanB = approvedClan(b, "War Delta", "WRD", "1129384756102938004");
		UUID teamA = team(clanA, "VAL");
		UUID teamB = team(clanB, "VAL");
		Instant later = Instant.now().plus(1, ChronoUnit.DAYS);

		// 다른 게임 · 없는 방식은 못 만듦
		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> wars.create(teamA, team(clanB, "OW2"), later, "단판", null, false, false, null))
			.hasMessageContaining("같은 게임");
		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> wars.create(teamA, teamB, later, "5판 3선승", null, false, false, null))
			.hasMessageContaining("방식");

		// 보낸 신청 취소 (받은 쪽은 409) → 두 번째는 409
		UUID w1 = wars.create(teamA, teamB, later, "단판", null, false, false, null);
		mvc.perform(delete("/api/clan-wars/" + w1).cookie(b)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("WAR_NOT_OUTGOING"));
		mvc.perform(delete("/api/clan-wars/" + w1).cookie(a)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/clan-wars/" + w1).cookie(a)).andExpect(status().isConflict());

		// 받은 신청 거절
		UUID w2 = wars.create(teamA, teamB, later, "단판", null, false, false, null);
		mvc.perform(post("/api/clan-wars/" + w2 + "/decline").cookie(b)).andExpect(status().isNoContent());
		assertThat(state(w2)).isEqualTo("CANCELED");

		// 48시간 무응답 → 화면에서 빠지고, 수락 409, 예약 작업이 CANCELED
		UUID w3 = wars.create(teamA, teamB, later, "단판", null, false, false, null);
		jdbc.update("UPDATE clan_wars SET proposal_until = now() - interval '1 minute' WHERE id = ?", w3);
		mvc.perform(get("/api/clan-wars/me").cookie(b)).andExpect(jsonPath("$.teams[1].matches.length()").value(0));
		mvc.perform(post("/api/clan-wars/" + w3 + "/accept").cookie(b)).andExpect(status().isConflict());
		job.run();
		assertThat(state(w3)).isEqualTo("CANCELED");

		// 결과가 다름 → 분쟁, 더 입력 못 함
		UUID w4 = wars.create(teamA, teamB, later, "3판 2선승", null, false, true, null);
		startedAgo(w4);
		report(a, w4, "2 : 0").andExpect(status().isNoContent());
		report(b, w4, "2 : 1").andExpect(status().isNoContent());
		assertThat(state(w4)).isEqualTo("DISPUTE");
		assertThat(jdbc.queryForObject("SELECT kind FROM clan_war_disputes WHERE war_id = ?", String.class, w4))
			.isEqualTo("MISMATCH");
		mvc.perform(get("/api/clan-wars/me").cookie(a))
				.andExpect(jsonPath("$.teams[1].game").value("발로란트"))
				.andExpect(jsonPath("$.teams[1].matches[0].state").value("DISPUTE"))
				.andExpect(jsonPath("$.teams[1].matches[0].ourReport").value("2 : 0"))
				.andExpect(jsonPath("$.teams[1].matches[0].theirReport").value("2 : 1"));
		report(a, w4, "2 : 1").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WAR_NOT_REPORTABLE"));

		// 남이 올린 · 아무 주소 스크린샷은 400
		UUID w5 = wars.create(teamA, teamB, later, "단판", null, false, true, null);
		startedAgo(w5);
		mvc.perform(post("/api/clan-wars/" + w5 + "/report").cookie(a).contentType(MediaType.APPLICATION_JSON)
				.content("{\"score\":\"0 : 1\",\"screenshots\":[\"https://evil.example/x.png\"]}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));

		// 한쪽만 입력 → 48시간 뒤 그 결과로 확정 (A 0:1 패 → B 승)
		report(a, w5, "0 : 1").andExpect(status().isNoContent());
		job.run();
		assertThat(state(w5)).isEqualTo("REPORTING");
		jdbc.update("UPDATE clan_wars SET auto_confirm_at = now() - interval '1 minute' WHERE id = ?", w5);
		job.run();
		assertThat(state(w5)).isEqualTo("DONE");
		mvc.perform(get("/api/clan-wars/me").cookie(b))
				.andExpect(jsonPath("$.teams[1].record.w").value(1))
				.andExpect(jsonPath("$.teams[1].rating").value(1016))
				.andExpect(jsonPath("$.teams[1].history[0].res").value("W"))
				.andExpect(jsonPath("$.teams[1].history[0].score").value("1 : 0"));
	}

	// ─────────── 도우미 ───────────

	private ResultActions lineup(Cookie who, UUID war, String... names) throws Exception {
		String json = "{\"members\":[" + String.join(",", java.util.Arrays.stream(names).map(n -> "\"" + n + "\"")
			.toList()) + "]}";
		return mvc.perform(put("/api/clan-wars/" + war + "/lineup").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content(json));
	}

	private ResultActions report(Cookie who, UUID war, String score) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/report").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"score\":\"" + score + "\"}"));
	}

	/** 경기 시각을 지난 것으로 (CHECK 없음 · 만든 시각보다 앞이어도 됨) */
	private void startedAgo(UUID war) {
		jdbc.update("UPDATE clan_wars SET starts_at = now() - interval '1 hour' WHERE id = ?", war);
	}

	private String state(UUID war) {
		return jdbc.queryForObject("SELECT state FROM clan_wars WHERE id = ?", String.class, war);
	}

	private UUID team(String clanId, String game) {
		return jdbc.queryForObject("SELECT id FROM clan_teams WHERE clan_id = ?::uuid AND game = ?", UUID.class,
				clanId, game);
	}

	/** 클랜원 + 게임 팀 명단 (가입 승인 흐름은 4-2 테스트에서 — 여기선 SQL 로) */
	private void addToTeam(String clanId, String email, String game, String position, String tier) {
		jdbc.update("""
				INSERT INTO clan_members (clan_id, user_id, role)
				SELECT ?::uuid, id, 'MEMBER' FROM users WHERE email = ?""", clanId, email);
		jdbc.update("""
				INSERT INTO clan_team_members (team_id, clan_id, game, user_id, position, tier)
				SELECT t.id, t.clan_id, t.game, u.id, ?, ? FROM clan_teams t, users u
				WHERE t.clan_id = ?::uuid AND t.game = ? AND u.email = ?""", position, tier, clanId, game, email);
	}

	private void setRoster(String clanId, String email, String game, String position, String tier) {
		jdbc.update("""
				UPDATE clan_team_members tm SET position = ?, tier = ?
				FROM users u WHERE u.id = tm.user_id AND u.email = ? AND tm.clan_id = ?::uuid AND tm.game = ?""",
				position, tier, email, clanId, game);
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
				{"email":"%s","password":"password123","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
