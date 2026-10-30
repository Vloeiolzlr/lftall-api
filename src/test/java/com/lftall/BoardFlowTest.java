package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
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
import com.lftall.board.BoardJob;
import com.lftall.war.WarRules;

import jakarta.servlet.http.Cookie;

// 4-7 통합 테스트: 상대 구함 글쓰기 → 목록 → 다른 클랜 신청 · 취소 · 같은 리그 검사 → 수정 · 마감 → 경기 시각 지나면 내림,
// 용병 지원(프로필 티어) · 용병 구함 신청 · 클랜의 제안 · 게임별 화면
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class BoardFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	BoardJob job;

	private static final String ROSTER5 = """
			[["t1","탱커","골드 1"],["d1","딜러","골드 2"],["d2","딜러","골드 3"],["h1","힐러","골드 1"],["h2","힐러","골드 2"]]""";

	/** 두 테스트가 서로의 글을 목록에서 보지 않게 */
	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM requests WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM clan_wars WHERE board_post_id IS NOT NULL"); // 다른 테스트가 글에서 만든 대전
		jdbc.update("DELETE FROM board_posts");
	}

	@Test
	void 상대_구함_신청_취소_수정_마감_내림() throws Exception {
		Cookie a = signupPlayer("board-a@lftall.gg", "BoardALeader");
		String clanA = approvedClan(a, "Board Alpha", "BDA", "1129384756102939011");
		Cookie b = signupPlayer("board-b@lftall.gg", "BoardBLeader");
		approvedClan(b, "Board Bravo", "BDB", "1129384756102939012");
		UUID teamB = team("BDB", "OW2");

		// 글쓰기 실패: 14일 넘게 · 명단 4명 · 이 게임에 없는 방식
		write(a, "OW2", "MATCH", kst(15, 20), "3판 2선승", ROSTER5, "[]").andExpect(status().isBadRequest());
		write(a, "OW2", "MATCH", kst(1, 20), "3판 2선승", "[[\"t1\",\"탱커\",\"골드 1\"]]", "[]")
				.andExpect(status().isBadRequest());
		write(a, "OW2", "MATCH", kst(1, 20), "단판", ROSTER5, "[]").andExpect(status().isBadRequest());
		String postId = id(write(a, "OW2", "MATCH", kst(1, 20), "3판 2선승", ROSTER5, "[]").andExpect(status().isOk()));

		// 목록: 로그인 없이도 보임 (배치 중 → 명단 평균 티어로 임시 리그 골드, 순위 0), mine 은 글쓴이만
		mvc.perform(get("/api/board").param("game", "OW2").param("server", "KR"))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].kind").value("MATCH"))
				.andExpect(jsonPath("$[0].league").value("골드"))
				.andExpect(jsonPath("$[0].author").value("Board Alpha"))
				.andExpect(jsonPath("$[0].tag").value("BDA"))
				.andExpect(jsonPath("$[0].href").value("/clans/" + clanA))
				.andExpect(jsonPath("$[0].rank").value(0))
				.andExpect(jsonPath("$[0].startsAt").value(kst(1, 20).toString()))
				.andExpect(jsonPath("$[0].format").value("3판 2선승"))
				.andExpect(jsonPath("$[0].roster", hasSize(5)))
				.andExpect(jsonPath("$[0].mine").doesNotExist());
		mvc.perform(get("/api/board").param("game", "VAL")).andExpect(jsonPath("$", hasSize(0)));
		mvc.perform(get("/api/board").cookie(a)).andExpect(jsonPath("$[0].mine").value(true));

		// 신청: 디스코드 없으면 409 → 연결 → 신청 → 다시 신청 409 · 우리 글 409
		apply(b, postId, null).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DISCORD_NOT_LINKED"));
		linkDiscord("board-b@lftall.gg");
		linkDiscord("board-a@lftall.gg");
		apply(b, postId, null).andExpect(status().isNoContent());
		apply(b, postId, null).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BOARD_APPLY_PENDING"));
		apply(a, postId, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWN_BOARD_POST"));
		assertThat(jdbc.queryForObject("""
				SELECT kind || ' ' || status FROM requests WHERE board_post_id = ?::uuid AND from_team_id = ?""",
				String.class, postId, teamB)).isEqualTo("MATCH PENDING");
		assertThat(jdbc.queryForObject("SELECT to_clan_id::text FROM requests WHERE board_post_id = ?::uuid",
				String.class, postId)).isEqualTo(clanA);

		// 취소 → 다른 리그면 409 LEAGUE_MISMATCH → 같은 리그로 다시 신청
		mvc.perform(delete("/api/board/" + postId + "/apply").cookie(b)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/board/" + postId + "/apply").cookie(b)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REQUEST_NOT_PENDING"));
		jdbc.update("UPDATE clan_teams SET league = '마스터' WHERE id = ?", teamB);
		apply(b, postId, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LEAGUE_MISMATCH"));
		jdbc.update("UPDATE clan_teams SET league = NULL WHERE id = ?", teamB);
		apply(b, postId, null).andExpect(status().isNoContent());

		// 수정: 남의 글 403 · 종류 변경 400 · 글쓴이 OK
		edit(b, postId, "MATCH", "hijack").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_BOARD_AUTHOR"));
		edit(a, postId, "MERC_WANTED", "kind change").andExpect(status().isBadRequest());
		edit(a, postId, "MATCH", "Tonight 5v5").andExpect(status().isNoContent());
		mvc.perform(get("/api/board")).andExpect(jsonPath("$[0].title").value("Tonight 5v5"));

		// 마감 → 받은 신청 CLOSED, 목록에서 빠짐, 신청 409
		mvc.perform(post("/api/board/" + postId + "/close").cookie(a)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT status FROM requests WHERE board_post_id = ?::uuid AND status <> 'CANCELED'""", String.class,
				postId)).isEqualTo("CLOSED");
		mvc.perform(get("/api/board")).andExpect(jsonPath("$", hasSize(0)));
		apply(b, postId, null).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BOARD_POST_CLOSED"));

		// 팀마다 열린 글 3개 → 4번째 409
		String p1 = id(write(a, "OW2", "MATCH", kst(2, 20), "3판 2선승", ROSTER5, "[]").andExpect(status().isOk()));
		write(a, "OW2", "MATCH", kst(3, 20), "3판 2선승", ROSTER5, "[]").andExpect(status().isOk());
		write(a, "OW2", "MATCH", kst(4, 20), "3판 2선승", ROSTER5, "[]").andExpect(status().isOk());
		write(a, "OW2", "MATCH", kst(5, 20), "3판 2선승", ROSTER5, "[]").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BOARD_POST_LIMIT"));

		// 경기 시각이 지나면 목록에서 빠지고, 예약 작업이 CLOSED 로 (대기 신청도)
		apply(b, p1, null).andExpect(status().isNoContent());
		jdbc.update("UPDATE board_posts SET starts_at = now() - interval '1 minute' WHERE id = ?::uuid", p1);
		mvc.perform(get("/api/board")).andExpect(jsonPath("$", hasSize(2)));
		job.run();
		assertThat(jdbc.queryForObject("SELECT status FROM board_posts WHERE id = ?::uuid", String.class, p1))
			.isEqualTo("CLOSED");
		assertThat(jdbc.queryForObject("SELECT status FROM requests WHERE board_post_id = ?::uuid", String.class, p1))
			.isEqualTo("CLOSED");
	}

	@Test
	void 용병_지원_용병_구함_제안_게임별_화면() throws Exception {
		Cookie lead = signupPlayer("merc-lead@lftall.gg", "MercLeader");
		approvedClan(lead, "Merc Clan", "MRC", "1129384756102939013");
		Cookie p = signupPlayer("merc-player@lftall.gg", "MercHealer");
		jdbc.update("""
				UPDATE player_profiles SET game = 'OW2', position = '힐러', current_tier = '마스터', tier_division = '2',
				       region = 'KR' WHERE nickname = 'MercHealer'""");
		linkDiscord("merc-player@lftall.gg");
		linkDiscord("merc-lead@lftall.gg");

		// 용병 지원: 프로필에 없는 포지션 티어 409 · 다른 게임 400 · 힐러 OK (티어는 프로필에서) · 두 번째 409
		write(p, "OW2", "MERC_OFFER", kst(1, 21), null, null, "[\"탱커\"]").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("TIER_MISSING"));
		write(p, "VAL", "MERC_OFFER", kst(1, 21), null, null, "[\"감시자\"]").andExpect(status().isBadRequest());
		String offer = id(write(p, "OW2", "MERC_OFFER", kst(1, 21), null, null, "[\"힐러\"]")
				.andExpect(status().isOk()));
		write(p, "OW2", "MERC_OFFER", kst(2, 21), null, null, "[\"힐러\"]").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BOARD_POST_LIMIT"));
		// 클랜장은 용병 지원 글을 못 씀 (그 게임 명단에 있음)
		jdbc.update("UPDATE player_profiles SET game = 'OW2', region = 'KR', position = '탱커', current_tier = '골드' WHERE nickname = 'MercLeader'");
		write(lead, "OW2", "MERC_OFFER", kst(1, 21), null, null, "[\"탱커\"]").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_IN_CLAN_GAME"));

		mvc.perform(get("/api/board").param("game", "OW2"))
				.andExpect(jsonPath("$[0].kind").value("MERC_OFFER"))
				.andExpect(jsonPath("$[0].league").value("마스터"))
				.andExpect(jsonPath("$[0].mercTier[0]").value("힐러"))
				.andExpect(jsonPath("$[0].mercTier[1]").value("마스터 2"))
				.andExpect(jsonPath("$[0].href").value("/players/" + jdbc.queryForObject(
						"SELECT id::text FROM player_profiles WHERE nickname = 'MercHealer'", String.class)))
				.andExpect(jsonPath("$[0].author").value("MercHealer"))
				.andExpect(jsonPath("$[0].tag").value(""))
				.andExpect(jsonPath("$[0].warMatches").value(0))
				.andExpect(jsonPath("$[0].rank").doesNotExist());

		// 용병 구함 → 선수 신청: 포지션 없으면 400 · 힐러로 OK (신청 사본에 프로필 티어)
		String wanted = id(write(lead, "OW2", "MERC_WANTED", kst(1, 22), "5판 3선승",
				"[[\"MercLeader\",\"탱커\",\"골드 1\"]]", "[\"힐러\"]").andExpect(status().isOk()));
		apply(p, wanted, null).andExpect(status().isBadRequest());
		apply(p, wanted, "힐러").andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT kind || ' ' || position || ' ' || (payload ->> 'tier') FROM requests WHERE board_post_id = ?::uuid""",
				String.class, wanted)).isEqualTo("MERC 힐러 마스터 2");

		// 클랜이 용병 지원 글에 제안 → 선수에게 (OFFER) · 선수 취소
		apply(lead, offer, null).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT r.kind FROM requests r JOIN player_profiles pp ON pp.user_id = r.to_user_id
				WHERE r.board_post_id = ?::uuid AND pp.nickname = 'MercHealer'""", String.class, offer))
			.isEqualTo("OFFER");
		mvc.perform(delete("/api/board/" + wanted + "/apply").cookie(p)).andExpect(status().isNoContent());

		// 게임별 화면: 클랜장은 팀 게임마다 (OW2 · VAL), 선수는 프로필 주 게임만
		mvc.perform(get("/api/board/games").cookie(lead))
				.andExpect(jsonPath("$", hasSize(2)))
				.andExpect(jsonPath("$[0].cfg.game").value("OW2"))
				.andExpect(jsonPath("$[0].cfg.server").value("KR"))
				.andExpect(jsonPath("$[0].viewer.clan.tag").value("MRC"))
				.andExpect(jsonPath("$[0].viewer.clan.league").value("골드"))
				.andExpect(jsonPath("$[0].posts", hasSize(2)));
		mvc.perform(get("/api/board/games").cookie(p))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].viewer.clan").isEmpty())
				.andExpect(jsonPath("$[0].viewer.tiers.힐러").value("마스터 2"))
				.andExpect(jsonPath("$[0].viewer.bestTier").value("마스터 2"));
		mvc.perform(get("/api/board/me").cookie(lead)).andExpect(jsonPath("$.clan.name").value("Merc Clan"));
		mvc.perform(get("/api/board/me")).andExpect(status().isUnauthorized());
	}

	// ─────────── 도우미 ───────────

	private static Instant kst(int days, int hour) {
		return LocalDate.now(WarRules.KST).plusDays(days).atTime(hour, 0).atZone(WarRules.KST).toInstant();
	}

	private ResultActions write(Cookie who, String game, String kind, Instant at, String format, String roster,
			String needs) throws Exception {
		String f = format == null ? "null" : "\"" + format + "\"";
		return mvc.perform(post("/api/board").cookie(who).contentType(MediaType.APPLICATION_JSON).content("""
				{"game":"%s","kind":"%s","title":"Looking for match","needs":%s,"startsAt":"%s","format":%s,
				 "body":"room by us","roster":%s,"minTier":"마스터 3"}""".formatted(game, kind, needs, at, f,
				roster == null ? "null" : roster)));
	}

	private ResultActions edit(Cookie who, String postId, String kind, String title) throws Exception {
		return mvc.perform(patch("/api/board/" + postId).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"kind":"%s","title":"%s","needs":[],"startsAt":"%s","format":"3판 2선승","body":"edited",
						 "roster":%s}""".formatted(kind, title, kst(1, 21), ROSTER5)));
	}

	private ResultActions apply(Cookie who, String postId, String position) throws Exception {
		String pos = position == null ? "null" : "\"" + position + "\"";
		return mvc.perform(post("/api/board/" + postId + "/apply").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"position\":" + pos + ",\"message\":\"gg\"}"));
	}

	private static String id(ResultActions r) throws Exception {
		return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
	}

	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
	}

	private UUID team(String tag, String game) {
		return jdbc.queryForObject("""
				SELECT t.id FROM clan_teams t JOIN clans c ON c.id = t.clan_id WHERE c.tag = ? AND t.game = ?""",
				UUID.class, tag, game);
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"},{"game":"VAL","server":"KR"}],
						 "intro":"board test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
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
