package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import com.lftall.clan.JoinRequestExpireJob;

import jakarta.servlet.http.Cookie;

// 4-2 통합 테스트: 가입 신청 → 클랜장 프로필에 보임 → 취소 · 거절 뒤 다시 신청 → 승인 (클랜원 · 팀 명단 · 선수 배지,
// 다른 클랜 대기 신청 CLOSED) → 48시간 만료. 디스코드 미연결 · 모집 안 함 · 팀 없음 · 중복 · 같은 게임 다른 클랜은 거절
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanJoinFlowTest {

	static final String JOIN_OW = """
			{"game":"오버워치 2","position":"힐러","tier":"다이아몬드","message":"Weekday evenings, mic ok"}""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	JoinRequestExpireJob expireJob;

	@Test
	void 가입_신청_취소_거절_승인_만료() throws Exception {
		Cookie leader = signupPlayer("join-leader@lftall.gg", "JoinLeader");
		String clanId = approvedClan(leader, "Join Clan", "JNC", "1129384756102935001");
		Cookie leader2 = signupPlayer("join-leader2@lftall.gg", "JoinLeader2");
		String clan2 = approvedClan(leader2, "Other Clan", "OTC", "1129384756102935002");
		Cookie player = signupPlayer("join-player@lftall.gg", "JoinPlayer");
		linkDiscord("join-player@lftall.gg");

		// 신청 → 대기 표시 · 같은 팀 중복은 409
		join(player, clanId, JOIN_OW).andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(player)).andExpect(jsonPath("$.myRequestPending").value(true));
		join(player, clanId, JOIN_OW).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("JOIN_REQUEST_PENDING"));

		// 클랜장 프로필에 신청이 보임
		mvc.perform(get("/api/clans/" + clanId).cookie(leader))
				.andExpect(jsonPath("$.requests.length()").value(1))
				.andExpect(jsonPath("$.requests[0].nickname").value("JoinPlayer"))
				.andExpect(jsonPath("$.requests[0].position").value("힐러"))
				.andExpect(jsonPath("$.requests[0].tier").value("다이아몬드"))
				.andExpect(jsonPath("$.requests[0].game").value("오버워치 2"))
				.andExpect(jsonPath("$.requests[0].when").value(endsWith("Z")));

		// 취소 → 대기 아님, 다시 취소하면 404
		mvc.perform(delete("/api/clans/" + clanId + "/join-requests/me").cookie(player))
				.andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(player)).andExpect(jsonPath("$.myRequestPending").value(false));
		mvc.perform(delete("/api/clans/" + clanId + "/join-requests/me").cookie(player))
				.andExpect(status().isNotFound());

		// 다시 신청 → 거절 → 같은 신청 다시 처리하면 409 → 바로 다시 신청 가능
		join(player, clanId, JOIN_OW).andExpect(status().isNoContent());
		String first = pendingId(leader, clanId);
		decide(leader, clanId, first, "decline").andExpect(status().isNoContent());
		decide(leader, clanId, first, "approve").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REQUEST_NOT_PENDING"));
		join(player, clanId, JOIN_OW).andExpect(status().isNoContent());

		// 다른 클랜 같은 게임에도 대기 신청 (대기는 여러 곳 가능)
		join(player, clan2, JOIN_OW).andExpect(status().isNoContent());

		// 클랜원이 아니면 처리 못 함 (403)
		String req = pendingId(leader, clanId);
		decide(player, clanId, req, "approve").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));
		decide(leader2, clanId, req, "approve").andExpect(status().isForbidden());

		// 승인 → 클랜원 + 오버워치 팀 명단, 다른 클랜 대기 신청은 CLOSED
		decide(leader, clanId, req, "approve").andExpect(status().isNoContent());
		mvc.perform(get("/api/clans/" + clanId).cookie(player))
				.andExpect(jsonPath("$.members[?(@.nickname == 'JoinPlayer')].role").value("MEMBER"))
				.andExpect(jsonPath("$.members[?(@.nickname == 'JoinPlayer')].position").value("힐러"))
				.andExpect(jsonPath("$.discordInvite").value("https://discord.gg/jnc"))
				.andExpect(jsonPath("$.myRequestPending").doesNotExist());
		mvc.perform(get("/api/clans/" + clanId).cookie(leader)).andExpect(jsonPath("$.requests").isEmpty());
		assertThat(jdbc.queryForObject("""
				SELECT status FROM requests WHERE kind = 'JOIN' AND to_clan_id = ?::uuid""", String.class, clan2))
			.isEqualTo("CLOSED");
		join(player, clan2, JOIN_OW).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_IN_CLAN_GAME"));

		// 선수 프로필 배지
		mvc.perform(get("/api/players/me").cookie(player))
				.andExpect(jsonPath("$.clan.clanId").value(clanId))
				.andExpect(jsonPath("$.clan.tag").value("JNC"))
				.andExpect(jsonPath("$.clan.role").value("MEMBER"));

		// 클랜원(MEMBER)도 처리 못 함
		Cookie other = signupPlayer("join-other@lftall.gg", "JoinOther");
		linkDiscord("join-other@lftall.gg");
		join(other, clanId, JOIN_OW).andExpect(status().isNoContent());
		String otherReq = pendingId(leader, clanId);
		decide(player, clanId, otherReq, "approve").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_CLAN_STAFF"));

		// 48시간 지나면 자동 마감 (지금은 기한을 SQL 로 당김)
		jdbc.update("UPDATE requests SET expires_at = now() - interval '1 minute' WHERE id = ?::uuid", otherReq);
		mvc.perform(get("/api/clans/" + clanId).cookie(other)).andExpect(jsonPath("$.myRequestPending").value(false));
		expireJob.run();
		assertThat(jdbc.queryForObject("SELECT status FROM requests WHERE id = ?::uuid", String.class, otherReq))
			.isEqualTo("CLOSED");
		decide(leader, clanId, otherReq, "approve").andExpect(status().isConflict());
		join(other, clanId, JOIN_OW).andExpect(status().isNoContent());
	}

	@Test
	void 가입_신청_거절() throws Exception {
		Cookie leader = signupPlayer("join-deny-leader@lftall.gg", "JoinDenyLeader");
		String clanId = approvedClan(leader, "Deny Clan", "DNC", "1129384756102935003");
		Cookie player = signupPlayer("join-deny-player@lftall.gg", "JoinDenyPlayer");
		Cookie org = signupOrg("join-deny-org@lftall.gg", "Join Deny Org");

		// 비로그인 401 · 구단 403
		mvc.perform(post("/api/clans/" + clanId + "/join-requests").contentType(MediaType.APPLICATION_JSON)
				.content(JOIN_OW)).andExpect(status().isUnauthorized());
		join(org, clanId, JOIN_OW).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_PLAYER"));

		// 디스코드 미연결
		join(player, clanId, JOIN_OW).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DISCORD_NOT_LINKED"));
		linkDiscord("join-deny-player@lftall.gg");

		// 형식: 메시지 10자 미만 · 없는 게임 팀 · 포지션 없음
		join(player, clanId, """
				{"game":"OW2","position":"힐러","tier":"골드","message":"hi"}""")
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		join(player, clanId, """
				{"game":"LOL","position":"정글","tier":"골드","message":"Weekday evenings, mic ok"}""")
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		join(player, clanId, """
				{"game":"OW2","position":"","tier":"골드","message":"Weekday evenings, mic ok"}""")
				.andExpect(status().isBadRequest());

		// 모집 안 하는 팀 (발로란트)
		join(player, clanId, """
				{"game":"VAL","position":"감시자","tier":"골드","message":"Weekday evenings, mic ok"}""")
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEAM_NOT_RECRUITING"));

		// 심사 중 클랜 · 없는 클랜 · 없는 신청
		Cookie pendingLeader = signupPlayer("join-deny-pending@lftall.gg", "JoinDenyPending");
		String pendingClan = JsonPath.read(createClan(pendingLeader, "Pending Clan", "PDC", "1129384756102935004")
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		join(player, pendingClan, JOIN_OW).andExpect(status().isNotFound());
		join(player, "not-a-uuid", JOIN_OW).andExpect(status().isNotFound());
		decide(leader, clanId, "00000000-0000-0000-0000-000000000000", "approve").andExpect(status().isNotFound());

		// 티어가 모집 조건보다 낮아도 신청은 됨 (화면이 경고)
		join(player, clanId, """
				{"game":"OW2","position":"딜러","tier":"브론즈","message":"Weekday evenings, mic ok"}""")
				.andExpect(status().isNoContent());
	}

	// ─────────── 도우미 ───────────

	/** 클랜 등록 → SQL 로 승인 (관리자 심사는 6단계). 오버워치 팀만 모집 중, 발로란트 팀은 모집 안 함 */
	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(createClan(leader, name, tag, serverId).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("""
				UPDATE clans SET status = 'APPROVED', verified_at = now(), discord_invite = ? WHERE id = ?::uuid""",
				"https://discord.gg/" + tag.toLowerCase(), clanId);
		jdbc.update("""
				UPDATE clan_teams SET status = 'ACTIVE', recruit_open = (game = 'OW2'), recruit_want = '{힐러}',
				       recruit_min_tier = '다이아몬드'
				WHERE clan_id = ?::uuid""", clanId);
		return clanId;
	}

	private ResultActions createClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		return mvc.perform(post("/api/clans").cookie(leader).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"},{"game":"VAL","server":"KR"}],
				 "intro":"join test","discordServerId":"%s"}""".formatted(name, tag, serverId)));
	}

	/** 디스코드 연결 (POST /api/me/discord 는 아직 없음 — SQL 로) */
	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
	}

	private ResultActions join(Cookie who, String clanId, String body) throws Exception {
		return mvc.perform(post("/api/clans/" + clanId + "/join-requests").cookie(who)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions decide(Cookie who, String clanId, String requestId, String action) throws Exception {
		return mvc.perform(post("/api/clans/" + clanId + "/join-requests/" + requestId + "/" + action).cookie(who));
	}

	/** 클랜장 프로필의 가장 최근 대기 신청 id */
	private String pendingId(Cookie leader, String clanId) throws Exception {
		return JsonPath.read(mvc.perform(get("/api/clans/" + clanId).cookie(leader)).andReturn().getResponse()
				.getContentAsString(), "$.requests[0].requestId");
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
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
