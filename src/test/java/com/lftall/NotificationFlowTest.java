package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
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
import com.lftall.notification.PartitionJob;
import com.lftall.war.WarRules;

import jakarta.servlet.http.Cookie;

// 5-1 통합 테스트: 상대 구함 신청 → 글쓴 클랜장에게 알림 (unread) → 읽음 → 수락하면 신청자에게 수락 · 확정 알림,
// 다른 신청자에게 마감 알림 → 결과 먼저 입력 · 확정 알림. 알림 스위치 · 목록 커서 · 지원 알림 · 파티션 작업
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class NotificationFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	PartitionJob partitions;

	private static final String ROSTER5 = """
			[["t1","탱커","골드 1"],["d1","딜러","골드 2"],["d2","딜러","골드 3"],["h1","힐러","골드 1"],["h2","힐러","골드 2"]]""";

	/** 다른 테스트의 글이 섞이지 않게 */
	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM requests WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM clan_wars WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM board_posts");
	}

	/** 공고 목록 테스트가 이 테스트 공고를 세지 않게 */
	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'Noti %')");
	}

	@Test
	void 상대_구함_신청부터_대전_확정까지_알림() throws Exception {
		Cookie a = signupPlayer("noti-a@lftall.gg", "NotiALeader");
		approvedClan(a, "Noti Alpha", "NTA", "1129384756102939031");
		Cookie b = signupPlayer("noti-b@lftall.gg", "NotiBLeader");
		approvedClan(b, "Noti Bravo", "NTB", "1129384756102939032");
		Cookie c = signupPlayer("noti-c@lftall.gg", "NotiCLeader");
		approvedClan(c, "Noti Charlie", "NTC", "1129384756102939033");
		for (String e : List.of("noti-a@lftall.gg", "noti-b@lftall.gg", "noti-c@lftall.gg")) {
			linkDiscord(e);
		}
		// 신청한 쪽은 미국 서부 시간대 → 문구의 경기 시각도 그 시간대로 (서머타임이면 PDT, 아니면 PST)
		jdbc.update("UPDATE users SET timezone = 'America/Los_Angeles' WHERE email = 'noti-b@lftall.gg'");

		mvc.perform(get("/api/notifications")).andExpect(status().isUnauthorized());
		String postId = id(write(a));
		apply(b, postId).andExpect(status().isNoContent());
		apply(c, postId).andExpect(status().isNoContent());
		String fromB = requestId(postId, "NTB");

		// 글쓴 클랜장: 받은 신청 알림 2건 (최신순), 안 읽음 · 신청함 링크 · 한국 시간 표기. 신청한 사람 본인은 0건
		mvc.perform(get("/api/notifications").cookie(a))
				.andExpect(jsonPath("$", hasSize(2)))
				.andExpect(jsonPath("$[1].kind").value("APPLY"))
				.andExpect(jsonPath("$[1].title").value("[NTB] Noti Bravo가 「Looking for match」에 대전 신청을 보냈어요"))
				.andExpect(jsonPath("$[1].body").value(containsString("골드 리그")))
				.andExpect(jsonPath("$[1].body").value(containsString("KST")))
				.andExpect(jsonPath("$[1].href").value("/inbox?id=" + fromB))
				.andExpect(jsonPath("$[1].cta").value("신청함에서 보기"))
				.andExpect(jsonPath("$[1].dm").value(false))
				.andExpect(jsonPath("$[1].unread").value(true))
				.andExpect(jsonPath("$[1].at").exists());
		mvc.perform(get("/api/notifications").cookie(b)).andExpect(jsonPath("$", hasSize(0)));

		// 읽음: 내 것만 (남의 것 · 없는 것 404), 두 번 읽어도 성공
		String first = JsonPath.read(mvc.perform(get("/api/notifications").cookie(a)).andReturn().getResponse()
				.getContentAsString(), "$[1].id");
		mvc.perform(post("/api/notifications/" + first + "/read").cookie(b)).andExpect(status().isNotFound());
		mvc.perform(post("/api/notifications/" + first + "/read").cookie(a)).andExpect(status().isNoContent());
		mvc.perform(post("/api/notifications/" + first + "/read").cookie(a)).andExpect(status().isNoContent());
		mvc.perform(post("/api/notifications/" + UUID.randomUUID() + "/read").cookie(a))
				.andExpect(status().isNotFound());
		mvc.perform(get("/api/notifications").cookie(a))
				.andExpect(jsonPath("$[1].unread").value(false))
				.andExpect(jsonPath("$[0].unread").value(true));
		mvc.perform(post("/api/notifications/read-all").cookie(a)).andExpect(status().isNoContent());
		mvc.perform(get("/api/notifications").cookie(a)).andExpect(jsonPath("$[0].unread").value(false));

		// 수락 → 신청자: 수락 알림 + 클랜대전 확정 알림 (그 사람 시간대), 다른 신청자: 마감 알림. 수락한 사람에게는 없음
		mvc.perform(post("/api/inbox/" + fromB + "/accept").cookie(a)).andExpect(status().isNoContent());
		mvc.perform(get("/api/notifications").cookie(b))
				.andExpect(jsonPath("$", hasSize(2)))
				.andExpect(jsonPath("$[?(@.kind == 'RESULT')].title").value(contains("[NTA] Noti Alpha가 대전 신청을 수락했어요")))
				.andExpect(jsonPath("$[?(@.kind == 'RESULT')].cta").value(contains("디스코드 보기")))
				.andExpect(jsonPath("$[?(@.kind == 'WAR')].title").value(contains("[NTA] Noti Alpha와 클랜대전이 확정됐어요")))
				.andExpect(jsonPath("$[?(@.kind == 'WAR')].href").value(contains("/clans/war")))
				.andExpect(jsonPath("$[?(@.kind == 'WAR')].body").value(contains(anyOf(containsString("PDT"), containsString("PST")))));
		mvc.perform(get("/api/notifications").cookie(c))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].kind").value("RESULT"))
				.andExpect(jsonPath("$[0].title").value("「Looking for match」 신청이 마감됐어요"));
		mvc.perform(get("/api/notifications").cookie(a)).andExpect(jsonPath("$", hasSize(2)));

		// 결과: A 가 먼저 입력 → B 에게 확인 요청, B 가 같은 결과 → 양쪽 확정 (입력한 B 본인 제외)
		UUID war = jdbc.queryForObject("SELECT id FROM clan_wars WHERE board_post_id = ?::uuid", UUID.class, postId);
		jdbc.update("UPDATE clan_wars SET starts_at = now() - interval '1 hour' WHERE id = ?", war);
		report(a, war, "2:1").andExpect(status().isNoContent());
		report(a, war, "2:0").andExpect(status().isNoContent()); // 고쳐도 알림은 한 번
		mvc.perform(get("/api/notifications").cookie(b))
				.andExpect(jsonPath("$", hasSize(3)))
				.andExpect(jsonPath("$[0].title").value("[NTA] Noti Alpha가 결과를 먼저 입력했어요 · 확인해 주세요"))
				.andExpect(jsonPath("$[0].body").value("상대 입력 2 : 1 — 우리 기준 1 : 2"));
		report(b, war, "0:2").andExpect(status().isNoContent());
		mvc.perform(get("/api/notifications").cookie(a))
				.andExpect(jsonPath("$[0].kind").value("WAR"))
				.andExpect(jsonPath("$[0].title").value("[NTB] Noti Bravo와 클랜대전 결과가 확정됐어요"))
				.andExpect(jsonPath("$[0].body").value(containsString("우리 기준 2 : 0 승 · 레이팅 +")));
		mvc.perform(get("/api/notifications").cookie(b)).andExpect(jsonPath("$", hasSize(3)));
	}

	@Test
	void 알림_스위치_목록_커서_지원_알림_파티션() throws Exception {
		Cookie p = signupPlayer("noti-player@lftall.gg", "NotiPlayer");

		// 선수 기본값 (이메일은 전부 꺼짐, 8-6), 이메일 가입은 EMAIL, 디스코드 미연결
		mvc.perform(get("/api/me/settings")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/me/settings").cookie(p))
				.andExpect(jsonPath("$.role").value("PLAYER"))
				.andExpect(jsonPath("$.loginMethod").value("EMAIL"))
				.andExpect(jsonPath("$.email").value("noti-player@lftall.gg"))
				.andExpect(jsonPath("$.roleLabel").value("선수"))
				.andExpect(jsonPath("$.discord.connected").value(false))
				.andExpect(jsonPath("$.discord.handle").doesNotExist())
				.andExpect(jsonPath("$.alerts.APPLY.email").value(false))
				.andExpect(jsonPath("$.alerts.WAR.email").value(false))
				.andExpect(jsonPath("$.alerts.WAR.dm").value(true))
				.andExpect(jsonPath("$.alerts.NOTICE.dm").value(false));
		alert(p, "WAR", "email", true).andExpect(status().isNoContent());
		alert(p, "BOGUS", "email", true).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		alert(p, "WAR", "sms", true).andExpect(status().isBadRequest());
		linkDiscord("noti-player@lftall.gg");
		mvc.perform(get("/api/me/settings").cookie(p))
				.andExpect(jsonPath("$.alerts.WAR.email").value(true))
				.andExpect(jsonPath("$.alerts.WAR.dm").value(true))
				.andExpect(jsonPath("$.discord.connected").value(true))
				.andExpect(jsonPath("$.discord.handle").value("noti-player"))
				.andExpect(jsonPath("$.discord.connectedAt").value(LocalDate.now(WarRules.KST).toString()));

		// 구단: 공고 · 공지 · 신고만, 다른 종류는 400
		Cookie org = signupOrg("noti-org@lftall.gg", "Noti Esports");
		mvc.perform(get("/api/me/settings").cookie(org))
				.andExpect(jsonPath("$.role").value("ORG"))
				.andExpect(jsonPath("$.roleLabel").value("구단 (Noti Esports 관리자)"))
				.andExpect(jsonPath("$.alerts.POSTING.dm").value(true))
				.andExpect(jsonPath("$.alerts.APPLY").doesNotExist());
		alert(org, "APPLY", "dm", false).andExpect(status().isBadRequest());

		// 지원 → 구단에 새 지원자 알림, 합격 → 선수에게 합격 알림
		completeProfile(p);
		String postingId = createPosting(org);
		String appId = JsonPath.read(mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(p)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hi\"}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.applicationId");
		mvc.perform(get("/api/notifications").cookie(org))
				.andExpect(jsonPath("$[0].kind").value("POSTING"))
				.andExpect(jsonPath("$[0].title").value("「영입」에 새 지원자가 있어요"))
				.andExpect(jsonPath("$[0].body").value("NotiPlayer · 탱커 · 마스터"))
				.andExpect(jsonPath("$[0].href").value("/me/org/postings/" + postingId + "/applicants"));
		mvc.perform(patch("/api/org/postings/" + postingId + "/applications/" + appId).cookie(org)
				.contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PASS\"}"))
				.andExpect(status().isOk());
		mvc.perform(get("/api/notifications").cookie(p))
				.andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].title").value("지원하신 「영입」 결과가 나왔어요 · 합격"))
				.andExpect(jsonPath("$[0].href").value("/postings/" + postingId));

		// 목록: 최신순 50개씩, cursor = 마지막 알림 id. 남의 · 이상한 cursor 는 400
		UUID me = jdbc.queryForObject("SELECT id FROM users WHERE email = 'noti-player@lftall.gg'", UUID.class);
		for (int i = 0; i < 55; i++) {
			jdbc.update("""
					INSERT INTO notifications (user_id, kind, title, href, cta, created_at)
					VALUES (?, 'NOTICE', ?, '/notices', '공지 보기', now() - make_interval(mins => ?))""",
					me, "notice " + i, i + 1);
		}
		String page1 = mvc.perform(get("/api/notifications").cookie(p))
				.andExpect(jsonPath("$", hasSize(50)))
				.andExpect(jsonPath("$[0].kind").value("POSTING"))
				.andExpect(jsonPath("$[1].title").value("notice 0"))
				.andReturn().getResponse().getContentAsString();
		String last = JsonPath.read(page1, "$[49].id");
		mvc.perform(get("/api/notifications").param("cursor", last).cookie(p))
				.andExpect(jsonPath("$", hasSize(6)))
				.andExpect(jsonPath("$[0].title").value("notice 49"));
		mvc.perform(get("/api/notifications").param("cursor", "nope").cookie(p)).andExpect(status().isBadRequest());
		mvc.perform(get("/api/notifications").param("cursor", last).cookie(org)).andExpect(status().isBadRequest());

		// 파티션 작업: 몇 번 돌려도 그대로, 3달 뒤 파티션까지 있음
		partitions.run();
		partitions.run();
		String ahead = LocalDate.now(java.time.ZoneOffset.UTC).withDayOfMonth(1).plusMonths(3).toString()
			.substring(0, 7).replace('-', '_');
		assertThat(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class,
				"notifications_" + ahead)).isTrue();
		assertThat(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class,
				"audit_log_" + ahead)).isTrue();
	}

	// ─────────── 도우미 ───────────

	private static Instant kst(int days, int hour) {
		return LocalDate.now(WarRules.KST).plusDays(days).atTime(hour, 0).atZone(WarRules.KST).toInstant();
	}

	private ResultActions write(Cookie who) throws Exception {
		return mvc.perform(post("/api/board").cookie(who).contentType(MediaType.APPLICATION_JSON).content("""
				{"game":"OW2","kind":"MATCH","title":"Looking for match","needs":[],"startsAt":"%s",
				 "format":"3판 2선승","body":"room by us","roster":%s}""".formatted(kst(1, 21), ROSTER5)))
				.andExpect(status().isOk());
	}

	private ResultActions apply(Cookie who, String postId) throws Exception {
		return mvc.perform(post("/api/board/" + postId + "/apply").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"message\":\"gg\"}"));
	}

	private ResultActions report(Cookie who, UUID war, String score) throws Exception {
		return mvc.perform(post("/api/clan-wars/" + war + "/report").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"score\":\"" + score + "\"}"));
	}

	private ResultActions alert(Cookie who, String alertId, String channel, boolean on) throws Exception {
		return mvc.perform(patch("/api/me/settings/alerts").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"alertId\":\"%s\",\"channel\":\"%s\",\"on\":%s}".formatted(alertId, channel, on)));
	}

	private String requestId(String postId, String tag) {
		return jdbc.queryForObject("""
				SELECT r.id::text FROM requests r JOIN clan_teams t ON t.id = r.from_team_id JOIN clans c ON c.id = t.clan_id
				WHERE r.board_post_id = ?::uuid AND c.tag = ?""", String.class, postId, tag);
	}

	private static String id(ResultActions r) throws Exception {
		return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
	}

	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"}],
						 "intro":"notification test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", clanId);
		return clanId;
	}

	private String createPosting(Cookie org) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "career":"무관","employmentType":"정규","region":"한국","always":true,
				 "discord":"noti#0001","blocks":[]}"""))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
	}

	private void completeProfile(Cookie player) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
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
