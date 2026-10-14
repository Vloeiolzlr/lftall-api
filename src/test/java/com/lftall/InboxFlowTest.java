package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import com.lftall.war.WarRules;

import jakarta.servlet.http.Cookie;

// 4-8 통합 테스트: 상대 구함 신청이 신청함에 보이고, 수락하면 클랜대전 SCHEDULED + 서로 디스코드 공개 + 다른 신청 마감,
// 용병 신청 거절(신청한 쪽엔 마감됨) · 용병 제안 수락 · 가입 신청 취소 · 수락
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InboxFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	private static final String ROSTER5 = """
			[["t1","탱커","골드 1"],["d1","딜러","골드 2"],["d2","딜러","골드 3"],["h1","힐러","골드 1"],["h2","힐러","골드 2"]]""";

	/** 다른 테스트의 글이 섞이지 않게 */
	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM requests WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM clan_wars WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM board_posts");
	}

	@Test
	void 상대_구함_수락하면_클랜대전과_디스코드() throws Exception {
		Cookie a = signupPlayer("inbox-a@lftall.gg", "InboxALeader");
		approvedClan(a, "Inbox Alpha", "IXA", "1129384756102939021");
		Cookie b = signupPlayer("inbox-b@lftall.gg", "InboxBLeader");
		String clanB = approvedClan(b, "Inbox Bravo", "IXB", "1129384756102939022");
		Cookie c = signupPlayer("inbox-c@lftall.gg", "InboxCLeader");
		approvedClan(c, "Inbox Charlie", "IXC", "1129384756102939023");
		linkDiscord("inbox-a@lftall.gg");
		linkDiscord("inbox-b@lftall.gg");
		linkDiscord("inbox-c@lftall.gg");
		UUID teamA = team("IXA");
		UUID teamB = team("IXB");

		String postId = id(write(a, "MATCH", "3판 2선승", ROSTER5, "[]"));
		apply(b, postId, null).andExpect(status().isNoContent());
		apply(c, postId, null).andExpect(status().isNoContent());
		String fromB = requestId(postId, "IXB");
		String fromC = requestId(postId, "IXC");

		// 글쓴 클랜: 받은 신청 2개 (신청자 디스코드 보임, 처음엔 안 읽음) · 배지 2
		mvc.perform(get("/api/inbox").cookie(a))
				.andExpect(jsonPath("$", hasSize(2)))
				.andExpect(jsonPath("$[1].id").value(fromB))
				.andExpect(jsonPath("$[1].box").value("received"))
				.andExpect(jsonPath("$[1].kind").value("MATCH"))
				.andExpect(jsonPath("$[1].status").value("PENDING"))
				.andExpect(jsonPath("$[1].unread").value(true))
				.andExpect(jsonPath("$[1].who").value("Inbox Bravo"))
				.andExpect(jsonPath("$[1].tag").value("IXB"))
				.andExpect(jsonPath("$[1].href").value("/clans/" + clanB))
				.andExpect(jsonPath("$[1].discord").value("inbox-b"))
				.andExpect(jsonPath("$[1].target").value("Looking for match"))
				.andExpect(jsonPath("$[1].msg").value("gg"))
				.andExpect(jsonPath("$[1].detail.game").value("OW2"))
				.andExpect(jsonPath("$[1].detail.format").value("3판 2선승"))
				.andExpect(jsonPath("$[1].detail.league").value("골드"))
				.andExpect(jsonPath("$[1].detail.promo").value(false))
				.andExpect(jsonPath("$[1].detail.rosterSize").value(1));
		mvc.perform(get("/api/inbox").cookie(a)).andExpect(jsonPath("$[1].unread").value(false));
		mvc.perform(get("/api/inbox/count").cookie(a)).andExpect(jsonPath("$.pending").value(2));
		mvc.perform(get("/api/inbox/count")).andExpect(status().isUnauthorized());

		// 신청한 클랜: 보낸 신청, 수락 전에는 상대 디스코드 없음 · 배지 0 · 내 보낸 신청은 수락 못 함(404)
		mvc.perform(get("/api/inbox").cookie(b))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].box").value("sent"))
				.andExpect(jsonPath("$[0].who").value("Inbox Alpha"))
				.andExpect(jsonPath("$[0].discord").doesNotExist());
		mvc.perform(get("/api/inbox/count").cookie(b)).andExpect(jsonPath("$.pending").value(0));
		mvc.perform(post("/api/inbox/" + fromB + "/accept").cookie(b)).andExpect(status().isNotFound());

		// 그 사이 리그가 바뀌었으면 409 LEAGUE_MISMATCH, 신청은 대기 그대로
		jdbc.update("UPDATE clan_teams SET league = '마스터' WHERE id = ?", teamB);
		mvc.perform(post("/api/inbox/" + fromB + "/accept").cookie(a)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("LEAGUE_MISMATCH"));
		assertThat(reqStatus(fromB)).isEqualTo("PENDING");
		jdbc.update("UPDATE clan_teams SET league = NULL WHERE id = ?", teamB);

		// 수락 → 클랜대전 SCHEDULED (a = 신청 팀), 글 마감, 다른 신청 CLOSED
		mvc.perform(post("/api/inbox/" + fromB + "/accept").cookie(a)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT state || ' ' || (team_a_id = ?) || ' ' || (team_b_id = ?) || ' ' || format
				FROM clan_wars WHERE board_post_id = ?::uuid""", String.class, teamB, teamA, postId))
			.isEqualTo("SCHEDULED true true 3판 2선승");
		assertThat(jdbc.queryForObject("SELECT status FROM board_posts WHERE id = ?::uuid", String.class, postId))
			.isEqualTo("CLOSED");
		assertThat(reqStatus(fromC)).isEqualTo("CLOSED");
		mvc.perform(post("/api/inbox/" + fromB + "/accept").cookie(a)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REQUEST_NOT_PENDING"));

		// 신청한 쪽: 수락됨 + 수락한 사람 디스코드 · 다른 클랜: 마감됨, 디스코드 없음
		mvc.perform(get("/api/inbox").cookie(b))
				.andExpect(jsonPath("$[0].status").value("ACCEPTED"))
				.andExpect(jsonPath("$[0].unread").value(true))
				.andExpect(jsonPath("$[0].discord").value("inbox-a"));
		mvc.perform(get("/api/inbox").cookie(c))
				.andExpect(jsonPath("$[0].status").value("CLOSED"))
				.andExpect(jsonPath("$[0].discord").doesNotExist());
		mvc.perform(get("/api/inbox").cookie(a))
				.andExpect(jsonPath("$[1].status").value("ACCEPTED"))
				.andExpect(jsonPath("$[1].discord").value("inbox-b"))
				.andExpect(jsonPath("$[0].status").value("CLOSED"))
				.andExpect(jsonPath("$[0].discord").doesNotExist());
		mvc.perform(get("/api/inbox/count").cookie(a)).andExpect(jsonPath("$.pending").value(0));
	}

	@Test
	void 용병_거절_제안_수락_가입_취소_수락() throws Exception {
		Cookie lead = signupPlayer("inbox-lead@lftall.gg", "InboxLeader");
		String clanId = approvedClan(lead, "Inbox Merc", "IXM", "1129384756102939024");
		Cookie p = signupPlayer("inbox-merc@lftall.gg", "InboxHealer");
		jdbc.update("""
				UPDATE player_profiles SET game = 'OW2', position = '힐러', current_tier = '마스터', tier_division = '2',
				       region = 'KR' WHERE nickname = 'InboxHealer'""");
		Cookie q = signupPlayer("inbox-join@lftall.gg", "InboxJoiner");
		linkDiscord("inbox-lead@lftall.gg");
		linkDiscord("inbox-merc@lftall.gg");
		linkDiscord("inbox-join@lftall.gg");

		// 용병 구함 → 선수 신청 → 클랜이 거절: 클랜엔 DECLINED, 선수엔 CLOSED, 디스코드는 양쪽 다 가림
		String wanted = id(write(lead, "MERC_WANTED", "5판 3선승", "[[\"InboxLeader\",\"탱커\",\"골드 1\"]]",
				"[\"힐러\"]"));
		apply(p, wanted, "힐러").andExpect(status().isNoContent());
		String merc = jdbc.queryForObject("SELECT id::text FROM requests WHERE board_post_id = ?::uuid", String.class,
				wanted);
		mvc.perform(get("/api/inbox").cookie(lead))
				.andExpect(jsonPath("$[0].kind").value("MERC"))
				.andExpect(jsonPath("$[0].who").value("InboxHealer"))
				.andExpect(jsonPath("$[0].href").value(org.hamcrest.Matchers.startsWith("/players/")))
				.andExpect(jsonPath("$[0].detail.position").value("힐러"))
				.andExpect(jsonPath("$[0].detail.tier").value("마스터 2"))
				.andExpect(jsonPath("$[0].detail.minTier").value("마스터 3"));
		mvc.perform(post("/api/inbox/" + merc + "/decline").cookie(p)).andExpect(status().isNotFound());
		mvc.perform(post("/api/inbox/" + merc + "/decline").cookie(lead)).andExpect(status().isNoContent());
		mvc.perform(get("/api/inbox").cookie(lead))
				.andExpect(jsonPath("$[0].status").value("DECLINED"))
				.andExpect(jsonPath("$[0].discord").doesNotExist());
		mvc.perform(get("/api/inbox").cookie(p))
				.andExpect(jsonPath("$[0].status").value("CLOSED"))
				.andExpect(jsonPath("$[0].discord").doesNotExist());

		// 용병 지원 → 클랜이 제안 → 선수 수락: 클랜 보낸 신청에 선수 디스코드, 글은 열린 채
		String offer = id(write(p, "MERC_OFFER", null, null, "[\"힐러\"]"));
		apply(lead, offer, null).andExpect(status().isNoContent());
		String offered = jdbc.queryForObject("SELECT id::text FROM requests WHERE board_post_id = ?::uuid",
				String.class, offer);
		mvc.perform(get("/api/inbox").cookie(p))
				.andExpect(jsonPath("$[0].kind").value("OFFER"))
				.andExpect(jsonPath("$[0].box").value("received"))
				.andExpect(jsonPath("$[0].who").value("Inbox Merc"))
				.andExpect(jsonPath("$[0].tag").value("IXM"))
				.andExpect(jsonPath("$[0].discord").value("inbox-lead"));
		mvc.perform(post("/api/inbox/" + offered + "/accept").cookie(p)).andExpect(status().isNoContent());
		mvc.perform(get("/api/inbox").cookie(lead))
				.andExpect(jsonPath("$[0].box").value("sent"))
				.andExpect(jsonPath("$[0].status").value("ACCEPTED"))
				.andExpect(jsonPath("$[0].who").value("InboxHealer"))
				.andExpect(jsonPath("$[0].discord").value("inbox-merc"));
		assertThat(jdbc.queryForObject("SELECT status FROM board_posts WHERE id = ?::uuid", String.class, offer))
			.isEqualTo("OPEN");

		// 가입 신청 → 신청함에서 취소 → 다시 신청 → 클랜장이 신청함에서 수락하면 팀 명단에
		jdbc.update("UPDATE clan_teams SET recruit_open = (game = 'OW2') WHERE clan_id = ?::uuid", clanId);
		join(q, clanId).andExpect(status().isNoContent());
		String first = joinId(clanId);
		mvc.perform(get("/api/inbox").cookie(q))
				.andExpect(jsonPath("$[0].kind").value("JOIN"))
				.andExpect(jsonPath("$[0].box").value("sent"))
				.andExpect(jsonPath("$[0].who").value("Inbox Merc"))
				.andExpect(jsonPath("$[0].target").value("Inbox Merc"))
				.andExpect(jsonPath("$[0].detail.game").value("OW2"))
				.andExpect(jsonPath("$[0].detail.position").value("힐러"));
		mvc.perform(delete("/api/inbox/" + first).cookie(lead)).andExpect(status().isNotFound());
		mvc.perform(delete("/api/inbox/" + first).cookie(q)).andExpect(status().isNoContent());
		assertThat(reqStatus(first)).isEqualTo("CANCELED");
		mvc.perform(delete("/api/inbox/" + first).cookie(q)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REQUEST_NOT_PENDING"));

		join(q, clanId).andExpect(status().isNoContent());
		String second = joinId(clanId);
		mvc.perform(get("/api/inbox/count").cookie(lead)).andExpect(jsonPath("$.pending").value(1));
		mvc.perform(post("/api/inbox/" + second + "/accept").cookie(lead)).andExpect(status().isNoContent());
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM clan_team_members tm JOIN player_profiles pp ON pp.user_id = tm.user_id
				WHERE pp.nickname = 'InboxJoiner' AND tm.game = 'OW2'""", Integer.class)).isEqualTo(1);
		mvc.perform(get("/api/inbox").cookie(q))
				.andExpect(jsonPath("$[0].status").value("ACCEPTED"))
				.andExpect(jsonPath("$[0].discord").value("inbox-lead"));
		mvc.perform(post("/api/inbox/" + UUID.randomUUID() + "/accept").cookie(lead)).andExpect(status().isNotFound());
	}

	// ─────────── 도우미 ───────────

	private static Instant kst(int days, int hour) {
		return LocalDate.now(WarRules.KST).plusDays(days).atTime(hour, 0).atZone(WarRules.KST).toInstant();
	}

	private ResultActions write(Cookie who, String kind, String format, String roster, String needs)
			throws Exception {
		String f = format == null ? "null" : "\"" + format + "\"";
		return mvc.perform(post("/api/board").cookie(who).contentType(MediaType.APPLICATION_JSON).content("""
				{"game":"OW2","kind":"%s","title":"Looking for match","needs":%s,"startsAt":"%s","format":%s,
				 "body":"room by us","roster":%s,"minTier":"마스터 3"}""".formatted(kind, needs, kst(1, 21), f,
				roster == null ? "null" : roster))).andExpect(status().isOk());
	}

	private ResultActions apply(Cookie who, String postId, String position) throws Exception {
		String pos = position == null ? "null" : "\"" + position + "\"";
		return mvc.perform(post("/api/board/" + postId + "/apply").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"position\":" + pos + ",\"message\":\"gg\"}"));
	}

	private ResultActions join(Cookie who, String clanId) throws Exception {
		return mvc.perform(post("/api/clans/" + clanId + "/join-requests").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"game":"OW2","position":"힐러","tier":"다이아몬드","message":"Weekday evenings, mic ok"}"""));
	}

	private String joinId(String clanId) {
		return jdbc.queryForObject("""
				SELECT id::text FROM requests WHERE kind = 'JOIN' AND to_clan_id = ?::uuid AND status = 'PENDING'""",
				String.class, clanId);
	}

	private String requestId(String postId, String tag) {
		return jdbc.queryForObject("""
				SELECT r.id::text FROM requests r JOIN clan_teams t ON t.id = r.from_team_id JOIN clans c ON c.id = t.clan_id
				WHERE r.board_post_id = ?::uuid AND c.tag = ?""", String.class, postId, tag);
	}

	private String reqStatus(String requestId) {
		return jdbc.queryForObject("SELECT status FROM requests WHERE id = ?::uuid", String.class, requestId);
	}

	private static String id(ResultActions r) throws Exception {
		return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
	}

	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
	}

	private UUID team(String tag) {
		return jdbc.queryForObject("""
				SELECT t.id FROM clan_teams t JOIN clans c ON c.id = t.clan_id WHERE c.tag = ? AND t.game = 'OW2'""",
				UUID.class, tag);
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"},{"game":"VAL","server":"KR"}],
						 "intro":"inbox test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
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
