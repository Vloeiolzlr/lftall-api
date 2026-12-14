package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.account.PurgeService;

import jakarta.servlet.http.Cookie;

// 6-9 통합 테스트: 본인 탈퇴 DELETE /api/me → 바로 로그아웃 · 정리 · 숨김 → 30일 뒤 개인정보 삭제 → 같은 이메일로 다시 가입.
// 클랜장은 409 CLAN_LEADER. 다른 테스트의 게시판 · 공고 정리와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = "lftall.test.db=withdraw")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WithdrawFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	PurgeService purge;

	@Test
	void 선수_탈퇴_바로_정리_30일뒤_삭제() throws Exception {
		Cookie leader = signupPlayer("wd-leader@lftall.gg", "WdLeader");
		String clanId = approvedClan(leader, "Withdraw Clan", "WDC", "1129384756102939901");
		Cookie p = signupPlayer("wd-player@lftall.gg", "WdHealer");
		completeProfile(p);
		linkDiscord("wd-player@lftall.gg");
		linkDiscord("wd-leader@lftall.gg");
		String playerId = playerId("WdHealer");
		UUID userId = userId("wd-player@lftall.gg");

		// 클랜원 + 오버워치 팀장 · 구단 공고 지원 · 용병 지원 글에 클랜의 제안 · 프로필 사진
		mvc.perform(post("/api/clans/" + clanId + "/join-requests").cookie(p).contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"OW2\",\"position\":\"tank\",\"tier\":\"diamond\",\"message\":\"Weekday evenings, mic ok\"}"))
				.andExpect(status().isNoContent());
		String requestId = jdbc.queryForObject("SELECT id::text FROM requests WHERE from_user_id = ? AND kind = 'JOIN'",
				String.class, userId);
		mvc.perform(post("/api/clans/" + clanId + "/join-requests/" + requestId + "/approve").cookie(leader))
				.andExpect(status().isNoContent());
		jdbc.update("UPDATE clan_teams SET lead_user_id = ? WHERE clan_id = ?::uuid AND game = 'OW2'", userId, clanId);
		Cookie org = signupOrg("wd-org1@lftall.gg", "Wd Esports");
		String postingId = createPosting(org);
		mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(p)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
				.andExpect(status().isCreated());
		UUID offer = jdbc.queryForObject("""
				INSERT INTO board_posts (kind, game, server, league, author_user_id, title, positions, starts_at, merc_tier)
				VALUES ('MERC_OFFER', 'OW2', 'KR', '마스터', ?, 'merc', '{힐러}', now() + interval '1 day', '["힐러","마스터"]')
				RETURNING id""", UUID.class, userId);
		jdbc.update("""
				INSERT INTO requests (kind, from_user_id, to_user_id, board_post_id, expires_at)
				VALUES ('OFFER', (SELECT id FROM users WHERE email = 'wd-leader@lftall.gg'), ?, ?, now() + interval '2 days')""",
				userId, offer);
		String avatar = upload(p, "AVATAR");
		assertThat(httpStatus(avatar)).isEqualTo(200);

		// 클랜장은 탈퇴 409 (넘기거나 해체한 뒤)
		mvc.perform(delete("/api/me").cookie(leader)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CLAN_LEADER"));

		// 탈퇴 → 204 + 쿠키 지움 → 세션 끊김 · 로그인 403 · 같은 이메일 가입 409
		Cookie cleared = mvc.perform(delete("/api/me").cookie(p)).andExpect(status().isNoContent())
				.andReturn().getResponse().getCookie("lftall_session");
		assertThat(cleared.getMaxAge()).isZero();
		mvc.perform(get("/api/auth/me").cookie(p)).andExpect(status().isUnauthorized());
		login("wd-player@lftall.gg").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("ACCOUNT_WITHDRAWING"));
		signup("wd-player@lftall.gg", "WdAgain").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));

		// 바로 정리: 지원 취소 · 클랜 나감 (팀장은 클랜장에게) · 게시판 글 마감 · 받은 제안 마감 · 프로필 404
		assertThat(jdbc.queryForObject("SELECT canceled_at IS NOT NULL FROM applications WHERE player_user_id = ?",
				Boolean.class, userId)).isTrue();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_members WHERE user_id = ?", Integer.class, userId))
				.isZero();
		assertThat(jdbc.queryForObject("""
				SELECT u.email::text FROM clan_teams t JOIN users u ON u.id = t.lead_user_id
				 WHERE t.clan_id = ?::uuid AND t.game = 'OW2'""", String.class, clanId)).isEqualTo("wd-leader@lftall.gg");
		assertThat(jdbc.queryForObject("SELECT status FROM board_posts WHERE id = ?", String.class, offer))
				.isEqualTo("CLOSED");
		assertThat(jdbc.queryForObject("SELECT status FROM requests WHERE board_post_id = ?", String.class, offer))
				.isEqualTo("CLOSED");
		mvc.perform(get("/api/players/" + playerId).cookie(leader)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("""
				SELECT reason FROM member_sanctions WHERE user_id = ? AND type = 'WITHDRAW'""", String.class, userId))
				.isEqualTo("본인 탈퇴");

		// 30일 전이면 안 지움 → 31일 지나면 지움
		assertThat(purge.purgeDue()).isZero();
		backdate(userId);
		assertThat(purge.purgeDue()).isEqualTo(1);
		assertThat(jdbc.queryForMap("SELECT email::text AS email, display_name, status, password_hash FROM users WHERE id = ?",
				userId)).containsEntry("email", "deleted-" + userId + "@deleted.invalid")
				.containsEntry("display_name", "탈퇴한 회원").containsEntry("status", "DELETED")
				.containsEntry("password_hash", null);
		assertThat(jdbc.queryForObject("""
				SELECT nickname::text || ' / ' || coalesce(bio, '-') || ' / ' || links::text FROM player_profiles
				 WHERE user_id = ?""", String.class, userId))
				.isEqualTo("탈퇴한 회원 #" + userId.toString().substring(28) + " / - / []");
		for (String table : new String[] { "user_identities", "uploads", "notifications", "alert_prefs" }) {
			assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + owner(table) + " = ?",
					Integer.class, userId)).as(table).isZero();
		}
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE player_user_id = ?", Integer.class,
				userId)).isZero();
		assertThat(httpStatus(avatar)).isNotEqualTo(200);
		// 게시판 글 · 제재 이력은 남음, 다시 돌려도 그대로
		assertThat(jdbc.queryForObject("SELECT count(*) FROM board_posts WHERE id = ?", Integer.class, offer)).isOne();
		assertThat(purge.purgeDue()).isZero();

		// 같은 이메일로 새 회원 가입
		signup("wd-player@lftall.gg", "WdAgain").andExpect(status().isCreated());
	}

	@Test
	void 구단_탈퇴_숨김_30일뒤_구단과_공고_삭제() throws Exception {
		Cookie org = signupOrg("wd-org2@lftall.gg", "Wd Leaving");
		String postingId = createPosting(org);
		String orgId = JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		Cookie p = signupPlayer("wd-player2@lftall.gg", "WdTank");
		completeProfile(p);
		mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(p)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
				.andExpect(status().isCreated());
		UUID userId = userId("wd-org2@lftall.gg");

		// 탈퇴 → 구단 · 공고 404, 열린 공고는 마감 (받은 지원은 30일 동안 그대로)
		mvc.perform(delete("/api/me").cookie(org)).andExpect(status().isNoContent());
		mvc.perform(get("/api/orgs/" + orgId).cookie(p)).andExpect(status().isNotFound());
		mvc.perform(get("/api/postings/" + postingId).cookie(p)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT status FROM postings WHERE id = ?::uuid", String.class, postingId))
				.isEqualTo("CLOSED");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE posting_id = ?::uuid", Integer.class,
				postingId)).isOne();

		// 31일 뒤 → 구단 · 공고 · 받은 지원 삭제, 회원 줄은 DELETED
		backdate(userId);
		assertThat(purge.purgeDue()).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM orgs WHERE owner_user_id = ?", Integer.class, userId))
				.isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM postings WHERE id = ?::uuid", Integer.class, postingId))
				.isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE posting_id = ?::uuid", Integer.class,
				postingId)).isZero();
		assertThat(jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, userId))
				.isEqualTo("DELETED");
	}

	// ─────────── 도우미 ───────────

	/** 탈퇴 대기 시작을 31일 전으로 */
	private void backdate(UUID userId) {
		jdbc.update("UPDATE users SET withdraw_requested_at = ? WHERE id = ?",
				java.sql.Timestamp.from(Instant.now().minus(31, ChronoUnit.DAYS)), userId);
	}

	private static String owner(String table) {
		return "uploads".equals(table) ? "owner_user_id" : "user_id";
	}

	/** 공개 파일 주소를 그냥 열어 봄 */
	private static int httpStatus(String url) throws Exception {
		try (HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
			return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.discarding())
					.statusCode();
		}
	}

	private String approvedClan(Cookie leader, String name, String tag, String serverId) throws Exception {
		String clanId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"%s","tag":"%s","divisions":[{"game":"OW2","server":"KR"}],
						 "intro":"withdraw test","discordServerId":"%s"}""".formatted(name, tag, serverId)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", clanId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE', recruit_open = true WHERE clan_id = ?::uuid", clanId);
		return clanId;
	}

	private String createPosting(Cookie org) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "career":"무관","employmentType":"정규","region":"한국","always":true,
				 "discord":"apply#0001","blocks":[]}"""))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
	}

	private void completeProfile(Cookie player) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"힐러","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
	}

	private String upload(Cookie who, String purpose) throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", "a.png", "image/png", out.toByteArray()))
				.param("purpose", purpose).cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
	}

	private String playerId(String nickname) {
		return jdbc.queryForObject("SELECT id::text FROM player_profiles WHERE nickname = ?", String.class, nickname);
	}

	private UUID userId(String email) {
		return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
	}

	private ResultActions login(String email) throws Exception {
		return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"Passw0rd!23\"}"));
	}

	private ResultActions signup(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)));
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
		return signup(email, nickname).andExpect(status().isCreated()).andReturn().getResponse()
				.getCookie("lftall_session");
	}

}
