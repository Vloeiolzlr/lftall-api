package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;
import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;

import jakarta.servlet.http.Cookie;

// 7-13 통합 테스트: 클랜 프로필 대전 기록(확정 경기만 · 양쪽 기준 점수) · 초대 링크(운영진도, discord.gg 만, "" 지움) ·
// 봇 상태(클랜장 · 운영진) · 봇을 내보낸 뒤 팀 추가 400 → 다시 초대(클랜 서버만) → 팀 추가 204
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanDiscordFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	DiscordClient discord;

	@Test
	void 프로필_대전_기록_확정_경기만() throws Exception {
		Cookie admin = operator("cdisc-op1@lftall.gg", "구름");
		String a = approvedClan(admin, leader("cdisc-a1@lftall.gg", "CdA"), "Disc Alpha", "DSA", "1300000000000000301");
		String b = approvedClan(admin, leader("cdisc-b1@lftall.gg", "CdB"), "Disc Beta", "DSB", "1300000000000000302");

		// a 가 3 : 1 로 이긴 확정 경기 + 아직 안 한 경기 (기록에 안 나옴)
		UUID done = war(a, b, "DONE", "3 : 1", true);
		war(a, b, "SCHEDULED", null, false);

		mvc.perform(get("/api/clans/" + a))
				.andExpect(jsonPath("$.matches.length()").value(1))
				.andExpect(jsonPath("$.matches[0].matchId").value(done.toString()))
				.andExpect(jsonPath("$.matches[0].result").value("W"))
				.andExpect(jsonPath("$.matches[0].opponent.tag").value("DSB"))
				.andExpect(jsonPath("$.matches[0].opponent.name").value("Disc Beta"))
				.andExpect(jsonPath("$.matches[0].kind").value("매치"))
				.andExpect(jsonPath("$.matches[0].game").value("오버워치 2"))
				.andExpect(jsonPath("$.matches[0].date").value("2026-10-01T12:00:00Z"))
				.andExpect(jsonPath("$.matches[0].score").value("3 : 1"))
				.andExpect(jsonPath("$.matches[0].ratingDelta").value(18));
		// 상대 쪽에서는 진 경기 · 점수 뒤집힘
		mvc.perform(get("/api/clans/" + b))
				.andExpect(jsonPath("$.matches.length()").value(1))
				.andExpect(jsonPath("$.matches[0].result").value("L"))
				.andExpect(jsonPath("$.matches[0].opponent.tag").value("DSA"))
				.andExpect(jsonPath("$.matches[0].score").value("1 : 3"))
				.andExpect(jsonPath("$.matches[0].ratingDelta").value(-18));
	}

	@Test
	void 초대_링크_운영진도_discord_gg_만() throws Exception {
		Cookie admin = operator("cdisc-op2@lftall.gg", "별빛");
		Cookie leader = leader("cdisc-l2@lftall.gg", "CdLead");
		String clanId = approvedClan(admin, leader, "Disc Two", "DST", "1300000000000000303");
		Cookie member = leader("cdisc-m2@lftall.gg", "CdMember");
		Cookie outsider = leader("cdisc-o2@lftall.gg", "CdOut");
		join(clanId, "cdisc-m2@lftall.gg", "MEMBER");

		// 클랜원도 403, 이상한 링크 400
		invite(member, clanId, "discord.gg/abc").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));
		invite(leader, clanId, "https://example.com/abc").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_INVITE_INVALID"));

		// discord.com/invite 도 받아서 https://discord.gg/코드 로 저장 → 클랜원에게만 보임
		invite(leader, clanId, " https://discord.com/invite/Nova-Clan ").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(member))
				.andExpect(jsonPath("$.discordInvite").value("https://discord.gg/Nova-Clan"));
		mvc.perform(get("/api/clans/" + clanId).cookie(outsider)).andExpect(jsonPath("$.discordInvite").doesNotExist());

		// 운영진도 바꿀 수 있음, "" 는 지움
		jdbc.update("""
				UPDATE clan_members SET role = 'STAFF'
				WHERE clan_id = ?::uuid AND user_id = (SELECT id FROM users WHERE email = 'cdisc-m2@lftall.gg')""", clanId);
		invite(member, clanId, "discord.gg/abc123").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(leader))
				.andExpect(jsonPath("$.discordInvite").value("https://discord.gg/abc123"));
		invite(member, clanId, "").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(leader)).andExpect(jsonPath("$.discordInvite").doesNotExist());
	}

	@Test
	void 봇_상태_내보내면_다시_초대() throws Exception {
		Cookie admin = operator("cdisc-op3@lftall.gg", "새벽");
		Cookie leader = leader("cdisc-l3@lftall.gg", "CdBot");
		String server = "1300000000000000304";
		String clanId = approvedClan(admin, leader, "Disc Three", "DSC", server);
		Cookie member = leader("cdisc-m3@lftall.gg", "CdBotMember");
		join(clanId, "cdisc-m3@lftall.gg", "MEMBER");

		// 비로그인 401 · 클랜원 403 · 클랜장은 봇 있음
		mvc.perform(get("/api/clans/" + clanId + "/discord")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/clans/" + clanId + "/discord").cookie(member)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));
		mvc.perform(get("/api/clans/" + clanId + "/discord").cookie(leader))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.serverId").value(server))
				.andExpect(jsonPath("$.name").value("Discord 0304"))
				.andExpect(jsonPath("$.members").value(38))
				.andExpect(jsonPath("$.botPresent").value(true));

		// 봇을 내보내면 botPresent=false · 팀 추가는 DISCORD_SERVER_NOT_FOUND
		((FakeDiscordClient) discord).kick(server);
		mvc.perform(get("/api/clans/" + clanId + "/discord").cookie(leader))
				.andExpect(jsonPath("$.botPresent").value(false))
				.andExpect(jsonPath("$.name").doesNotExist());
		addTeam(leader, clanId).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_SERVER_NOT_FOUND"));

		// 다시 초대: 클랜원은 NOT_CLAN_STAFF 로 돌아감
		MockHttpServletResponse denied = mvc.perform(get("/api/clans/discord/invite").cookie(member)
				.param("clanId", clanId).param("redirect", "/me/clan")).andExpect(status().isFound())
				.andReturn().getResponse();
		assertThat(denied.getRedirectedUrl()).isEqualTo("http://localhost:3000/me/clan?discord=error&code=NOT_CLAN_STAFF");

		// 다른 서버에 초대하면 DISCORD_WRONG_SERVER (기록 안 함)
		MockHttpServletResponse start = mvc.perform(get("/api/clans/discord/invite").cookie(leader)
				.param("clanId", clanId).param("redirect", "/me/clan")).andExpect(status().isFound())
				.andReturn().getResponse();
		var q = UriComponentsBuilder.fromUriString(start.getRedirectedUrl()).build().getQueryParams();
		assertThat(q.getFirst("guild_id")).isEqualTo(server); // 클랜 서버를 미리 고름
		mvc.perform(get("/api/clans/discord/callback").cookie(leader, start.getCookie("lftall_discord_oauth"))
				.param("code", q.getFirst("code")).param("state", q.getFirst("state"))
				.param("guild_id", "1300000000000000399"))
				.andExpect(r -> assertThat(r.getResponse().getRedirectedUrl())
						.isEqualTo("http://localhost:3000/me/clan?discord=error&code=DISCORD_WRONG_SERVER"));

		// 클랜 서버로 다시 초대 → 봇 돌아옴 → 팀 추가 신청 됨
		start = mvc.perform(get("/api/clans/discord/invite").cookie(leader).param("clanId", clanId))
				.andExpect(status().isFound()).andReturn().getResponse();
		q = UriComponentsBuilder.fromUriString(start.getRedirectedUrl()).build().getQueryParams();
		mvc.perform(get("/api/clans/discord/callback").cookie(leader, start.getCookie("lftall_discord_oauth"))
				.param("code", q.getFirst("code")).param("state", q.getFirst("state"))
				.param("guild_id", q.getFirst("guild_id")))
				.andExpect(r -> assertThat(r.getResponse().getRedirectedUrl())
						.isEqualTo("http://localhost:3000/me/clan?discord=invited"));
		mvc.perform(get("/api/clans/" + clanId + "/discord").cookie(leader))
				.andExpect(jsonPath("$.botPresent").value(true));
		addTeam(leader, clanId).andExpect(status().isNoContent());
	}

	// ─────────── 도우미 ───────────

	/** 두 클랜의 OW2 팀 사이 대전 (a 가 이김, a 기준 점수) */
	private UUID war(String a, String b, String state, String score, boolean done) {
		return jdbc.queryForObject("""
				INSERT INTO clan_wars (game, server, team_a_id, team_b_id, format, starts_at, state,
				                       final_score, winner_team_id, a_delta, b_delta, confirmed_at)
				SELECT 'OW2', 'KR', ta.id, tb.id, '5판 3선승', ?::timestamptz, ?, ?,
				       CASE WHEN ? THEN ta.id END, CASE WHEN ? THEN 18 END, CASE WHEN ? THEN -18 END,
				       CASE WHEN ? THEN now() END
				FROM clan_teams ta, clan_teams tb
				WHERE ta.clan_id = ?::uuid AND ta.game = 'OW2' AND tb.clan_id = ?::uuid AND tb.game = 'OW2'
				RETURNING id""", UUID.class,
				done ? "2026-10-01T12:00:00Z" : Instant.now().plusSeconds(86_400).toString(), state, score,
				done, done, done, done, a, b);
	}

	private void join(String clanId, String email, String role) {
		jdbc.update("INSERT INTO clan_members (clan_id, user_id, role) SELECT ?::uuid, id, ? FROM users WHERE email = ?",
				clanId, role, email);
	}

	private ResultActions invite(Cookie who, String clanId, String link) throws Exception {
		return mvc.perform(patch("/api/clans/" + clanId).cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content("{\"discordInvite\":\"" + link + "\"}"));
	}

	private ResultActions addTeam(Cookie who, String clanId) throws Exception {
		return mvc.perform(post("/api/clans/" + clanId + "/divisions").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content("{\"game\":\"VAL\",\"server\":\"KR\"}"));
	}

	/** 클랜 등록(OW2 팀) → 관리자 승인 → clanId */
	private String approvedClan(Cookie admin, Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"}],"intro":"Disc clan","discordServerId":"%s"}
						""".formatted(name, tag, serverId)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		mvc.perform(post("/api/admin/clans/" + clanId + "/approve").cookie(admin)).andExpect(status().isNoContent());
		return clanId;
	}

	/** 2단계 인증을 등록한 운영자를 넣고 로그인 → 관리자 세션 쿠키 */
	private Cookie operator(String email, String name) throws Exception {
		String secret = Totp.newSecret();
		UUID userId = jdbc.queryForObject("""
				INSERT INTO users (email, password_hash, role, display_name) VALUES (?, ?, 'ADMIN', ?) RETURNING id""",
				UUID.class, email, encoder.encode("Passw0rd!23"), name);
		jdbc.update("""
				INSERT INTO admin_accounts (user_id, name, email, level, status, totp_secret, joined_at)
				VALUES (?, ?, ?, 'OPERATOR', 'ACTIVE', ?, now())""", userId, name, email, totp.encrypt(secret));
		String challenge = JsonPath.read(mvc.perform(post("/api/auth/admin/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.challenge");
		return mvc.perform(post("/api/auth/admin/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + Totp.code(secret, Totp.step(Instant.now())) + "\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	/** 프로필까지 채운 선수 (클랜 등록 조건) */
	private Cookie leader(String email, String nickname) throws Exception {
		Cookie c = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
		mvc.perform(patch("/api/players/me").cookie(c).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
		return c;
	}

}
