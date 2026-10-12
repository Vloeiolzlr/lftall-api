package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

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

import jakarta.servlet.http.Cookie;

// 4-1 통합 테스트: 디스코드 확인 → 클랜 등록(PENDING) → 클랜장만 프로필을 봄 → 승인(지금은 SQL) 뒤 목록 · 공개 프로필.
// 태그 · 디스코드 중복, 두 번째 클랜, 같은 게임 다른 클랜, 구단 계정, 디스코드 조건 미달은 거절
// 가짜 디스코드 확인: 서버 id 끝이 000 이면 멤버 3명, 999 면 관리자 아님, 나머지는 통과
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClanFlowTest {

	static final String PASS = "1129384756102934471";
	static final String FEW_MEMBERS = "1201384756102930000";
	static final String NOT_ADMIN = "988384756102931999";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 클랜_등록_심사_대기_승인_뒤_목록_프로필() throws Exception {
		Cookie leader = signupPlayer("clan-leader@lftall.gg", "ClanLeader");
		completeProfile(leader);
		Cookie player = signupPlayer("clan-viewer@lftall.gg", "ClanViewer");

		// 디스코드 확인: 생성 시각은 UTC ISO (age 문자열 대신)
		mvc.perform(get("/api/clans/discord/verify").param("serverId", PASS).cookie(leader))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.serverId").value(PASS))
				.andExpect(jsonPath("$.members").value(38))
				.andExpect(jsonPath("$.inviterIsAdmin").value(true))
				.andExpect(jsonPath("$.createdAt").value(endsWith("Z")))
				.andExpect(jsonPath("$.age").doesNotExist());

		// 등록 → { clanId }, PENDING + 심사 1건
		String clanId = JsonPath.read(create(leader, "Busan Barrier", "BSB", PASS,
				"{\"game\":\"오버워치 2\",\"server\":\"KR\"},{\"game\":\"VAL\",\"server\":\"ASIA\"}")
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.clanId");
		assertThat(jdbc.queryForObject("SELECT status FROM clans WHERE id = ?::uuid", String.class, clanId))
			.isEqualTo("PENDING");
		Map<String, Object> review = jdbc.queryForMap("""
				SELECT status, kind, teams::text AS teams, discord_check::text AS discord
				FROM clan_reviews WHERE clan_id = ?::uuid""", clanId);
		assertThat(review.get("status")).isEqualTo("PENDING");
		assertThat(review.get("kind")).isEqualTo("NEW");
		assertThat((String) review.get("teams")).contains("오버워치 2", "발로란트", "ClanLeader", "탱커", "마스터");
		assertThat((String) review.get("discord")).contains(PASS);

		// 심사 중: 목록에 없고, 다른 사람은 404, 클랜장은 봄
		mvc.perform(get("/api/clans")).andExpect(jsonPath("$[?(@.clanId == '" + clanId + "')]").isEmpty());
		mvc.perform(get("/api/clans/" + clanId)).andExpect(status().isNotFound());
		mvc.perform(get("/api/clans/" + clanId).cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/clans/" + clanId).cookie(leader))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.verified").value(false))
				.andExpect(jsonPath("$.game").value("오버워치 2"))
				.andExpect(jsonPath("$.server").value("KR"))
				.andExpect(jsonPath("$.rating").value(1000))
				.andExpect(jsonPath("$.division").value(2))
				.andExpect(jsonPath("$.leaderName").value("ClanLeader"))
				.andExpect(jsonPath("$.divisions.length()").value(2))
				.andExpect(jsonPath("$.divisions[1].game").value("발로란트"))
				.andExpect(jsonPath("$.divisions[1].league").value("배치 중"))
				.andExpect(jsonPath("$.members[0].role").value("LEADER"))
				.andExpect(jsonPath("$.members[0].position").value("탱커"))
				.andExpect(jsonPath("$.members[0].joinedAt").value(endsWith("Z")))
				.andExpect(jsonPath("$.members[0].games['발로란트'][0]").value(""))
				.andExpect(jsonPath("$.matches").isEmpty())
				.andExpect(jsonPath("$.requests").isEmpty())
				.andExpect(jsonPath("$.myRequestPending").doesNotExist());

		// 승인 (관리자 화면은 6단계 — 지금은 SQL 로)
		jdbc.update("""
				UPDATE clans SET status = 'APPROVED', verified_at = now(), discord_invite = 'https://discord.gg/bsb'
				WHERE id = ?::uuid""", clanId);
		jdbc.update("""
				UPDATE clan_teams SET status = 'ACTIVE', recruit_open = (game = 'OW2'), recruit_want = '{탱커}'
				WHERE clan_id = ?::uuid""", clanId);

		// 목록: 필터 · 검색
		String mine = "$[?(@.clanId == '" + clanId + "')]";
		mvc.perform(get("/api/clans").param("game", "OW2").param("recruiting", "true"))
				.andExpect(status().isOk())
				.andExpect(jsonPath(mine + ".members").value(1))
				.andExpect(jsonPath(mine + ".teams[0].want[0]").value("탱커"))
				.andExpect(jsonPath(mine + ".teams[0].placing").value(true))
				.andExpect(jsonPath(mine + ".teams[1].want").value(org.hamcrest.Matchers.contains((Object) null)));
		mvc.perform(get("/api/clans").param("server", "NA")).andExpect(jsonPath(mine).isEmpty());
		mvc.perform(get("/api/clans").param("game", "VAL").param("recruiting", "true"))
				.andExpect(jsonPath(mine).isEmpty());
		mvc.perform(get("/api/clans").param("q", "bsb").param("sort", "members")).andExpect(jsonPath(mine).isNotEmpty());

		// 공개 프로필: 비로그인 · 남은 초대 링크 없음, 선수는 myRequestPending, 클랜원은 초대 링크
		mvc.perform(get("/api/clans/" + clanId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.verified").value(true))
				.andExpect(jsonPath("$.recruiting.open").value(true))
				.andExpect(jsonPath("$.discordInvite").doesNotExist())
				.andExpect(jsonPath("$.requests").doesNotExist())
				.andExpect(jsonPath("$.myRequestPending").doesNotExist());
		mvc.perform(get("/api/clans/" + clanId).cookie(player))
				.andExpect(jsonPath("$.discordInvite").doesNotExist())
				.andExpect(jsonPath("$.myRequestPending").value(false));
		mvc.perform(get("/api/clans/" + clanId).cookie(leader))
				.andExpect(jsonPath("$.discordInvite").value("https://discord.gg/bsb"));
	}

	@Test
	void 클랜_등록_거절() throws Exception {
		Cookie a = signupPlayer("clan-deny-a@lftall.gg", "ClanDenyA");
		Cookie b = signupPlayer("clan-deny-b@lftall.gg", "ClanDenyB");
		Cookie org = signupOrg("clan-deny-org@lftall.gg", "Clan Deny Org");
		String ow = "{\"game\":\"OW2\",\"server\":\"KR\"}";

		// 비로그인 401 · 구단 계정 403
		mvc.perform(post("/api/clans").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/clans/discord/verify").param("serverId", PASS)).andExpect(status().isUnauthorized());
		create(org, "Org Clan", "ORGC", PASS, ow).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_PLAYER"));

		// 형식 · 디스코드 조건
		create(a, "Bad Tag", "B-1", PASS, ow).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_CLAN_TAG"));
		create(a, "No Team", "NOT", PASS, "").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		create(a, "Few", "FEW", FEW_MEMBERS, ow).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_CHECK_FAILED"));
		create(a, "Not Admin", "NADM", NOT_ADMIN, ow).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_CHECK_FAILED"));
		create(a, "No Server", "NOSV", "abc", ow).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DISCORD_SERVER_NOT_FOUND"));

		// 중복: 태그(대소문자 무시) · 디스코드 서버 · 두 번째 클랜
		String clanId = JsonPath.read(create(a, "Dup Clan", "DUP", "1129384756102934472", ow)
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		create(b, "Dup Again", "dup", "1129384756102934473", ow).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CLAN_TAG_TAKEN"));
		create(b, "Same Server", "SAME", "1129384756102934472", ow).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DISCORD_SERVER_TAKEN"));
		create(a, "Second", "SEC", "1129384756102934474", "{\"game\":\"LOL\",\"server\":\"KR\"}")
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_CLAN_STAFF"));

		// 게임마다 클랜 1곳: b 를 a 클랜 오버워치 팀에 넣으면 오버워치 팀 클랜은 못 만듦 (다른 게임은 됨)
		String userB = jdbc.queryForObject("SELECT id::text FROM users WHERE email = 'clan-deny-b@lftall.gg'",
				String.class);
		jdbc.update("INSERT INTO clan_members (clan_id, user_id) VALUES (?::uuid, ?::uuid)", clanId, userB);
		jdbc.update("""
				INSERT INTO clan_team_members (team_id, clan_id, game, user_id, position, tier)
				SELECT id, clan_id, game, ?::uuid, '힐러', '다이아몬드' FROM clan_teams WHERE clan_id = ?::uuid""",
				userB, clanId);
		create(b, "B Clan", "BCL", "1129384756102934475", ow).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_IN_CLAN_GAME"));
		create(b, "B Clan", "BCL", "1129384756102934475", "{\"game\":\"LOL\",\"server\":\"NA\"}")
				.andExpect(status().isOk());

		// 없는 id
		mvc.perform(get("/api/clans/not-a-uuid")).andExpect(status().isNotFound());
	}

	private ResultActions create(Cookie who, String name, String tag, String serverId, String divisions)
			throws Exception {
		return mvc.perform(post("/api/clans").cookie(who).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"%s","tag":"%s","divisions":[%s],"intro":"Busan clan","discordServerId":"%s"}
				""".formatted(name, tag, divisions, serverId)));
	}

	private void completeProfile(Cookie player) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
	}

	private Cookie signupOrg(String email, String orgName) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"password123","role":"ORG","orgName":"%s","gameTitles":["OW2"],"agreedToTerms":true}
				""".formatted(email, orgName)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"password123","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
