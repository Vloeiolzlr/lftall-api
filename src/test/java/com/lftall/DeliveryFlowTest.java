package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

import com.jayway.jsonpath.JsonPath;
import com.lftall.auth.SessionService;
import com.lftall.common.mail.Mailer;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.DiscordClient.DiscordUser;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.notification.DeliveryService;
import com.lftall.war.WarRules;

import jakarta.servlet.http.Cookie;

// 5-2 통합 테스트 (가짜 디스코드 · 가짜 메일):
// 상대 구함 신청 → DM 켠 클랜장에게 DM 1건 · 알림 dm true, DM · 이메일 끈 사람은 사이트 알림만,
// 이메일은 이메일 스위치를 켠 사람만 (기본 꺼짐, 디스코드 미연결 · DM 막힘이어도 대신 안 보냄, 8-6). 가입 승인 DM 의 초대 링크, 공고 지원 이메일은 공고 연락 이메일로.
// 디스코드 연결 · 해제 · 봇 초대 → 서버 확인
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DeliveryFlowTest {

	private static final String ROSTER5 = """
			[["t1","탱커","골드 1"],["d1","딜러","골드 2"],["d2","딜러","골드 3"],["h1","힐러","골드 1"],["h2","힐러","골드 2"]]""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	DeliveryService deliveries;

	@Autowired
	DiscordClient discord;

	@Autowired
	Mailer mailer;

	@Autowired
	SessionService sessions;

	private FakeDiscordClient fake() {
		return (FakeDiscordClient) discord;
	}

	/** 다른 테스트의 글이 섞이지 않게 */
	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM requests WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM clan_wars WHERE board_post_id IS NOT NULL");
		jdbc.update("DELETE FROM board_posts");
	}

	@Test
	void 받은_신청은_스위치대로_DM_이메일() throws Exception {
		Cookie b = signupPlayer("dlv-b@lftall.gg", "DlvB");
		approvedClan(b, "Dlv Bravo", "DLB", "1129384756102938102");
		link("dlv-b@lftall.gg", "300000000000000102", "@dlv_b");

		// A: DM 켬 (기본값) + 이메일 켬, 디스코드 연결
		Cookie a = signupPlayer("dlv-a@lftall.gg", "DlvA");
		approvedClan(a, "Dlv Alpha", "DLA", "1129384756102938101");
		link("dlv-a@lftall.gg", "300000000000000101", "@dlv_a");
		alert(a, "APPLY", "email", true);
		// C: 디스코드는 있지만 받은 신청 DM · 이메일 끔 → 사이트 알림만
		Cookie c = signupPlayer("dlv-c@lftall.gg", "DlvC");
		approvedClan(c, "Dlv Charlie", "DLC", "1129384756102938103");
		link("dlv-c@lftall.gg", "300000000000000103", "@dlv_c");
		alert(c, "APPLY", "dm", false);
		alert(c, "APPLY", "email", false);
		// D: DM 켰는데 디스코드 미연결, 이메일은 끔 → 사이트 알림만
		Cookie d = signupPlayer("dlv-d@lftall.gg", "DlvD");
		approvedClan(d, "Dlv Delta", "DLD", "1129384756102938104");
		alert(d, "APPLY", "email", false);
		// E: DM 을 막아 둔 디스코드 (가짜: id 끝 403), 이메일은 끔 → DM 실패, 이메일 안 감
		Cookie e = signupPlayer("dlv-e@lftall.gg", "DlvE");
		approvedClan(e, "Dlv Echo", "DLE", "1129384756102938105");
		link("dlv-e@lftall.gg", "300000000000000403", "@dlv_e");
		alert(e, "APPLY", "email", false);

		String postA = id(write(a));
		String postC = id(write(c));
		String postD = id(write(d));
		String postE = id(write(e));
		for (String post : new String[] { postA, postC, postD, postE }) {
			apply(b, post).andExpect(status().isNoContent());
		}
		// 보내기 전: 알림은 쌓였고 dm 은 아직 false
		mvc.perform(get("/api/notifications").cookie(a)).andExpect(jsonPath("$[0].dm").value(false));

		deliveries.sendDue();

		// A: DM 1건 (문구 = 사이트 알림 + 신청자 디스코드 + 신청함 링크) + 이메일 1건, 알림 dm true
		assertThat(fake().sentTo("300000000000000101")).hasSize(1).first().satisfies(dm -> assertThat(dm.content())
				.contains("**[DLB] Dlv Bravo가 「Looking for match」에 대전 신청을 보냈어요**")
				.contains("신청자 디스코드: @dlv_b")
				.contains("신청함에서 보기 → http://localhost:3000/inbox?id="));
		// 박스: 제목 한 줄 + 지원 색 띠 + 확인 버튼 + 알림 시각, 로컬(http)이라 로고 없음 (7-16)
		assertThat(fake().sentTo("300000000000000101").getFirst().dm()).satisfies(dm -> {
			assertThat(dm.text()).isEqualTo(dm.title()).contains("대전 신청을 보냈어요");
			assertThat(dm.color()).isEqualTo(0x22D3EE);
			assertThat(dm.body()).contains("신청자 디스코드: @dlv_b");
			assertThat(dm.url()).startsWith("http://localhost:3000/inbox?id=");
			assertThat(dm.footer()).isEqualTo("LFTALL · 알림 설정에서 끌 수 있어요");
			assertThat(dm.iconUrl()).isNull();
			assertThat(dm.at()).isNotNull();
			assertThat(dm.buttons()).singleElement().satisfies(button -> {
				assertThat(button.label()).isEqualTo("신청함에서 보기");
				assertThat(button.url()).isEqualTo(dm.url());
			});
		});
		assertThat(mailer.sentTo("dlv-a@lftall.gg")).hasSize(1).first().satisfies(m -> {
			assertThat(m.subject()).isEqualTo("[LFTALL] [DLB] Dlv Bravo가 「Looking for match」에 대전 신청을 보냈어요");
			assertThat(m.html()).contains("http://localhost:3000/inbox?id=");
		});
		mvc.perform(get("/api/notifications").cookie(a)).andExpect(jsonPath("$[0].dm").value(true));

		// C: 사이트 알림만
		assertThat(fake().sentTo("300000000000000103")).isEmpty();
		assertThat(mailer.sentTo("dlv-c@lftall.gg")).isEmpty();
		mvc.perform(get("/api/notifications").cookie(c))
				.andExpect(jsonPath("$[0].kind").value("APPLY"))
				.andExpect(jsonPath("$[0].dm").value(false));

		// D: 디스코드 미연결 · 이메일 끔 → 사이트 알림만
		assertThat(mailer.sentTo("dlv-d@lftall.gg")).isEmpty();
		mvc.perform(get("/api/notifications").cookie(d)).andExpect(jsonPath("$[0].dm").value(false));

		// E: DM 막힘 → FAILED, 이메일로 대신 보내지 않음
		assertThat(fake().sentTo("300000000000000403")).isEmpty();
		assertThat(deliveryStatus("dlv-e@lftall.gg", "DM")).isEqualTo("FAILED");
		deliveries.sendDue();
		assertThat(mailer.sentTo("dlv-e@lftall.gg")).isEmpty();
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM notification_deliveries d JOIN users u ON u.id = d.user_id
				WHERE u.email = 'dlv-e@lftall.gg' AND d.channel = 'EMAIL' AND d.status <> 'SKIPPED'""", Integer.class)).isZero();
		mvc.perform(get("/api/notifications").cookie(e)).andExpect(jsonPath("$[0].dm").value(false));

		// 다시 돌려도 더 안 보냄
		deliveries.sendDue();
		assertThat(fake().sentTo("300000000000000101")).hasSize(1);
	}

	@Test
	void 일시_실패는_다시_보내고_가입_승인_DM엔_초대_링크_공고_지원은_연락_이메일로() throws Exception {
		Cookie leader = signupPlayer("dlv-leader@lftall.gg", "DlvLeader");
		String clanId = approvedClan(leader, "Dlv Join", "DLJ", "1129384756102938201");
		jdbc.update("UPDATE clans SET discord_invite = 'https://discord.gg/dlvjoin' WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET recruit_open = true, recruit_want = '{힐러}' WHERE clan_id = ?::uuid", clanId);
		alert(leader, "APPLY", "email", true);
		Cookie player = signupPlayer("dlv-joiner@lftall.gg", "DlvJoiner");
		link("dlv-joiner@lftall.gg", "300000000000000201", "@dlv_joiner");
		alert(player, "RESULT", "email", true);
		// 클랜장 디스코드는 일시 실패 (가짜: id 끝 500)
		link("dlv-leader@lftall.gg", "300000000000000500", "@dlv_leader");

		mvc.perform(post("/api/clans/" + clanId + "/join-requests").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"game":"오버워치 2","position":"힐러","tier":"다이아몬드","message":"Weekday evenings, mic ok"}"""))
				.andExpect(status().isNoContent());
		deliveries.sendDue();
		// 클랜장 DM: 1번째 시도 실패 → 1분 뒤 다시 (아직 PENDING, 시도 1회)
		assertThat(deliveryStatus("dlv-leader@lftall.gg", "DM")).isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("""
				SELECT attempts FROM notification_deliveries d JOIN users u ON u.id = d.user_id
				WHERE u.email = 'dlv-leader@lftall.gg' AND channel = 'DM'""", Integer.class)).isEqualTo(1);
		// 4번까지 해 보고 FAILED, 이메일로 대신 안 보냄 (클랜장은 이메일 스위치를 켜 둬서 처음부터 1통 받음 → 더 안 늘어남)
		for (int i = 0; i < 3; i++) {
			jdbc.update("UPDATE notification_deliveries SET next_at = now() WHERE status = 'PENDING'");
			deliveries.sendDue();
		}
		assertThat(deliveryStatus("dlv-leader@lftall.gg", "DM")).isEqualTo("FAILED");
		assertThat(mailer.sentTo("dlv-leader@lftall.gg")).hasSize(1);

		// 승인 → 신청자 DM 에 봇이 만든 1회용 초대 링크, 이메일엔 저장된 링크
		String requestId = JsonPath.read(mvc.perform(get("/api/clans/" + clanId).cookie(leader)).andReturn()
				.getResponse().getContentAsString(), "$.requests[0].requestId");
		mvc.perform(post("/api/clans/" + clanId + "/join-requests/" + requestId + "/approve").cookie(leader))
				.andExpect(status().isNoContent());
		deliveries.sendDue();
		assertThat(fake().sentTo("300000000000000201")).hasSize(1).first().satisfies(dm -> assertThat(dm.content())
				.contains("가입이 승인됐어요")
				.contains("클랜 디스코드 참가 → https://discord.gg/fake8201"));
		assertThat(fake().sentTo("300000000000000201").getFirst().dm().buttons()).hasSize(2).last()
				.satisfies(button -> assertThat(button.url()).isEqualTo("https://discord.gg/fake8201"));
		assertThat(mailer.sentTo("dlv-joiner@lftall.gg")).hasSize(1).first()
				.satisfies(m -> assertThat(m.text()).contains("https://discord.gg/dlvjoin"));

		// 공고 지원 → 구단 이메일은 공고의 연락 이메일로
		Cookie org = signupOrg("dlv-org@lftall.gg", "Dlv Esports");
		alert(org, "POSTING", "email", true);
		String postingId = JsonPath.read(mvc.perform(post("/api/postings").cookie(org)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"title":"Dlv 영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
						 "career":"무관","employmentType":"정규","region":"한국","always":true,
						 "email":"recruit@dlv.gg","blocks":[]}"""))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.postingId");
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
		mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hi\"}"))
				.andExpect(status().isCreated());
		deliveries.sendDue();
		assertThat(mailer.sentTo("recruit@dlv.gg")).hasSize(1).first()
				.satisfies(m -> assertThat(m.subject()).isEqualTo("[LFTALL] 「Dlv 영입」에 새 지원자가 있어요"));
		assertThat(mailer.sentTo("dlv-org@lftall.gg")).isEmpty();
		jdbc.update("DELETE FROM postings WHERE id = ?::uuid", postingId); // 공고 목록 테스트에 안 섞이게
	}

	@Test
	void 디스코드_연결_해제_봇_초대() throws Exception {
		Cookie p = signupPlayer("dlv-link@lftall.gg", "DlvLink");
		mvc.perform(post("/api/me/discord").cookie(p)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_NOT_LINKED"));
		// 비로그인 → 프론트 로그인 화면
		mvc.perform(get("/api/me/discord/connect")).andExpect(status().isFound())
				.andExpect(r -> assertThat(r.getResponse().getRedirectedUrl())
						.isEqualTo("http://localhost:3000/login?next=/me/settings"));

		// 연결: 시작 → (가짜 디스코드가 바로) 콜백 → 저장 · 공식 서버 가입 → 설정 화면
		fake().nextUser(new DiscordUser("300000000000000301", "@winter", "Winter"));
		assertThat(connect(p, "/me/settings")).isEqualTo("http://localhost:3000/me/settings?discord=connected");
		assertThat(fake().joined()).contains("100000000000000777/300000000000000301");
		mvc.perform(post("/api/me/discord").cookie(p)).andExpect(jsonPath("$.handle").value("@winter"));
		mvc.perform(get("/api/me/settings").cookie(p))
				.andExpect(jsonPath("$.discord.connected").value(true))
				.andExpect(jsonPath("$.discord.displayName").value("Winter"))
				.andExpect(jsonPath("$.discord.connectedAt").value(LocalDate.now(WarRules.KST).toString()));

		// 같은 디스코드를 다른 회원이 연결 → DISCORD_TAKEN, state 가 다르면 DISCORD_STATE
		Cookie other = signupPlayer("dlv-other@lftall.gg", "DlvOther");
		fake().nextUser(new DiscordUser("300000000000000301", "@winter", "Winter"));
		assertThat(connect(other, null)).isEqualTo("http://localhost:3000/me/settings?discord=error&code=DISCORD_TAKEN");
		mvc.perform(get("/api/me/discord/callback").param("code", "fake-1").param("state", "nope").cookie(other))
				.andExpect(r -> assertThat(r.getResponse().getRedirectedUrl())
						.isEqualTo("http://localhost:3000/me/settings?discord=error&code=DISCORD_STATE"));

		// 해제 → 연결 없음 · DM 스위치 모두 꺼짐 (이메일은 그대로)
		mvc.perform(delete("/api/me/discord").cookie(p)).andExpect(status().isNoContent());
		mvc.perform(get("/api/me/settings").cookie(p))
				.andExpect(jsonPath("$.discord.connected").value(false))
				.andExpect(jsonPath("$.alerts.APPLY.dm").value(false))
				.andExpect(jsonPath("$.alerts.WAR.dm").value(false))
				.andExpect(jsonPath("$.alerts.APPLY.email").value(false));

		// 디스코드로 가입한 계정(비밀번호 · 구글 없음)은 해제 못 함
		UUID dcUser = jdbc.queryForObject("""
				INSERT INTO users (email, role, display_name) VALUES ('dlv-dc@lftall.gg', 'PLAYER', 'DlvDc') RETURNING id""",
				UUID.class);
		jdbc.update("INSERT INTO user_identities (user_id, provider, provider_user_id, handle) VALUES (?, 'DISCORD', ?, '@dc')",
				dcUser, "300000000000000302");
		Cookie dc = new Cookie("lftall_session", sessions.create(dcUser, "test", "127.0.0.1"));
		mvc.perform(delete("/api/me/discord").cookie(dc)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DISCORD_LOGIN_ACCOUNT"));

		// 봇 초대: 초대 전 verify 는 400 → 초대(가짜: serverId 로 고름) → 콜백 → verify 가 그 서버를 확인
		mvc.perform(get("/api/clans/discord/verify").cookie(p)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_NOT_INVITED"));
		MockHttpServletResponse start = mvc.perform(get("/api/clans/discord/invite").cookie(p)
				.param("serverId", "1129384756102938301")).andExpect(status().isFound()).andReturn().getResponse();
		var q = UriComponentsBuilder.fromUriString(start.getRedirectedUrl()).build().getQueryParams();
		assertThat(start.getRedirectedUrl()).startsWith("http://localhost:8080/api/clans/discord/callback");
		mvc.perform(get("/api/clans/discord/callback").cookie(p, start.getCookie("lftall_discord_oauth"))
				.param("code", q.getFirst("code")).param("state", q.getFirst("state"))
				.param("guild_id", q.getFirst("guild_id")))
				.andExpect(r -> assertThat(r.getResponse().getRedirectedUrl())
						.isEqualTo("http://localhost:3000/me/clan/new?discord=invited"));
		mvc.perform(get("/api/clans/discord/verify").cookie(p))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.serverId").value("1129384756102938301"))
				.andExpect(jsonPath("$.members").value(38))
				.andExpect(jsonPath("$.inviterIsAdmin").value(true))
				.andExpect(jsonPath("$.recentActivity").value(true));
	}

	// ─────────── 도우미 ───────────

	/** 연결 시작 → 콜백까지 따라가서 마지막 프론트 주소 */
	private String connect(Cookie who, String redirect) throws Exception {
		var req = get("/api/me/discord/connect").cookie(who);
		if (redirect != null) {
			req.param("redirect", redirect);
		}
		MockHttpServletResponse start = mvc.perform(req).andExpect(status().isFound()).andReturn().getResponse();
		var q = UriComponentsBuilder.fromUriString(start.getRedirectedUrl()).build().getQueryParams();
		return mvc.perform(get("/api/me/discord/callback").cookie(who, start.getCookie("lftall_discord_oauth"))
				.param("code", q.getFirst("code")).param("state", q.getFirst("state")))
				.andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
	}

	private String deliveryStatus(String email, String channel) {
		return jdbc.queryForObject("""
				SELECT d.status FROM notification_deliveries d JOIN users u ON u.id = d.user_id
				WHERE u.email = ? AND d.channel = ? ORDER BY d.created_at DESC LIMIT 1""", String.class, email, channel);
	}

	private void link(String email, String discordId, String handle) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', ?, ? FROM users WHERE email = ?""", discordId, handle, email);
	}

	private void alert(Cookie who, String alertId, String channel, boolean on) throws Exception {
		mvc.perform(patch("/api/me/settings/alerts").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"alertId\":\"%s\",\"channel\":\"%s\",\"on\":%s}".formatted(alertId, channel, on)))
				.andExpect(status().isNoContent());
	}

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

	private static String id(ResultActions r) throws Exception {
		return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"}],
						 "intro":"delivery test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", clanId);
		return clanId;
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
