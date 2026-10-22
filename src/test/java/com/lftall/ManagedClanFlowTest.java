package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.lftall.admin.Totp;

import jakarta.servlet.http.Cookie;

// #112 통합 테스트: 미가입 클랜 모집 글 대신 올리기 — 비관리자 404 · 클랜 만들기(가입 링크 필수) · 고치기 →
// 클랜 목록 · 프로필 managed (인증 · 레이팅 없음) · 모집 글 (허락 메모 필수, 상시) → 목록 · 상세 배지 · 링크 (허락 메모는 안 나감) →
// 사이트 안 가입 신청 409 · 신고는 숨김만 · 마감 · 삭제 · 처리 기록 → 같은 태그 진짜 클랜 가입 가능 →
// 넘겨주기 (태그, 심사 중 409 · 없음 404) → 모집 글이 그 클랜 것 (게시 중 글이 있으면 마감으로)
// 관리자를 만들어서 다른 테스트("관리자 없음")와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = "lftall.test.db=managed-clan")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ManagedClanFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Totp totp;

	@Autowired
	PasswordEncoder encoder;

	@Test
	void 대신_올리고_넘겨주기() throws Exception {
		Cookie admin = admin("managed-clan-admin@lftall.gg", "민지");
		Cookie player = signupPlayer("managed-clan-player@lftall.gg", "NovaFan");
		linkDiscord("managed-clan-player@lftall.gg");

		// 비관리자는 주소도 없음 (404)
		mvc.perform(get("/api/admin/managed-clans").cookie(player)).andExpect(status().isNotFound());

		// 클랜 만들기 — 가입 링크는 필수 · http(s) 만
		createClan(admin, "javascript:alert(1)").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		String clanId = JsonPath.read(createClan(admin, "https://open.kakao.com/o/nova")
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.clanId");

		// 고치기 — 게임 팀 통째로 바꿈
		mvc.perform(patch("/api/admin/managed-clans/" + clanId).cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content(clanForm("https://discord.gg/nova", "[{\"game\":\"OW2\",\"server\":\"KR\"},"
						+ "{\"game\":\"발로란트\",\"server\":\"KR\"}]")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.divisions.length()").value(2))
				.andExpect(jsonPath("$.externalJoinUrl").value("https://discord.gg/nova"));

		// 프로필 · 목록: managed, 인증 · 레이팅 · 리그 · 클랜원 없음
		mvc.perform(get("/api/clans/" + clanId).cookie(player))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.managed").value(true))
				.andExpect(jsonPath("$.verified").value(false))
				.andExpect(jsonPath("$.externalJoinUrl").value("https://discord.gg/nova"))
				.andExpect(jsonPath("$.rating").value(0))
				.andExpect(jsonPath("$.members.length()").value(0))
				.andExpect(jsonPath("$.divisions[0].leadId").doesNotExist())
				.andExpect(jsonPath("$.divisions[0].league").doesNotExist())
				.andExpect(jsonPath("$.myRequestPending").doesNotExist());
		mvc.perform(get("/api/clans").param("q", "Nova Managed").param("game", "VAL"))
				.andExpect(jsonPath("$[0].managed").value(true))
				.andExpect(jsonPath("$[0].teams[0].rating").value(0));
		// 랭킹 · 클랜대전에 쓰는 ACTIVE 팀이 아님
		assertThat(jdbc.queryForList("SELECT DISTINCT status FROM clan_teams WHERE clan_id = ?::uuid", String.class,
				clanId)).containsExactly("MANAGED");

		// 사이트 안 가입 신청은 막힘
		mvc.perform(post("/api/clans/" + clanId + "/join-requests").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"game":"OW2","position":"탱커","tier":"마스터","message":"가입하고 싶어요 열심히 할게요"}"""))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXTERNAL_JOIN_ONLY"));

		// 모집 글 — 허락 메모 필수, 일반 클랜에는 대신 못 올림 (404)
		createRecruit(admin, clanId, "Nova recruits tanks", "OPEN", "").andExpect(status().isBadRequest());
		Cookie leader = signupPlayer("managed-clan-leader@lftall.gg", "RealNovaLead");
		String realId = JsonPath.read(mvc.perform(post("/api/clans").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"Real Nova","tag":"nova","divisions":[{"game":"OW2","server":"KR"}],
						 "intro":"the real one","discordServerId":"1129384756102937112"}"""))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.clanId");
		createRecruit(admin, realId, "Nova recruits tanks", "OPEN", "디코 DM 허락 10/22")
				.andExpect(status().isNotFound());

		String first = JsonPath.read(createRecruit(admin, clanId, "Nova recruits tanks", "OPEN", "디코 DM 허락 10/22")
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		createRecruit(admin, clanId, "Nova second post", "OPEN", "디코 DM 허락 10/22")
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECRUIT_ALREADY_OPEN"));

		// 목록 · 상세: 배지 + 원문 · 가입 링크, 상시 모집, 허락 메모는 안 나감
		mvc.perform(get("/api/recruits").param("q", "Nova recruits"))
				.andExpect(jsonPath("$[0].managed").value(true))
				.andExpect(jsonPath("$[0].closesAt").value(Matchers.nullValue()))
				.andExpect(jsonPath("$[0].games", Matchers.contains("오버워치 2", "발로란트")));
		mvc.perform(get("/api/recruits/" + first).cookie(player))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.managed").value(true))
				.andExpect(jsonPath("$.verified").value(false))
				.andExpect(jsonPath("$.sourceUrl").value("https://discord.com/channels/1/2/3"))
				.andExpect(jsonPath("$.externalJoinUrl").value("https://discord.gg/nova"))
				.andExpect(jsonPath("$.permissionNote").doesNotExist())
				.andExpect(jsonPath("$.teams[0].league").value(Matchers.nullValue()));
		mvc.perform(post("/api/recruits/" + first + "/join").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"interestGames\":[],\"message\":\"\"}"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXTERNAL_JOIN_ONLY"));

		// 관리자: 수정 화면 · 수정 · 목록
		mvc.perform(get("/api/admin/managed-recruits/" + first).cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.permissionNote").value("디코 DM 허락 10/22"))
				.andExpect(jsonPath("$.recruit.title").value("Nova recruits tanks"));
		mvc.perform(patch("/api/admin/managed-recruits/" + first).cookie(admin)
				.contentType(MediaType.APPLICATION_JSON)
				.content(body("Nova recruits tanks now", "OPEN", "디코 DM 허락 10/22 · 제목 수정")))
				.andExpect(status().isOk());
		mvc.perform(get("/api/admin/managed-clans").cookie(admin))
				.andExpect(jsonPath("$[0].clan.clanId").value(clanId))
				.andExpect(jsonPath("$[0].recruits[0].title").value("Nova recruits tanks now"))
				.andExpect(jsonPath("$[0].recruits[0].status").value("OPEN"));

		// 신고: 경고 · 정지는 제재할 회원이 없어서 409, 숨김은 됨
		mvc.perform(post("/api/reports").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"kind":"모집","targetId":"%s","reason":"허위 모집","text":""}""".formatted(first)))
				.andExpect(status().isNoContent());
		UUID caseId = jdbc.queryForObject("SELECT id FROM report_cases WHERE target_id = ?::uuid AND status = 'OPEN'",
				UUID.class, first);
		mvc.perform(post("/api/admin/reports/" + caseId + "/resolve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"WARN\",\"ownerMessage\":\"경고\"}"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_MEMBER_TO_SANCTION"));
		mvc.perform(post("/api/admin/reports/" + caseId + "/dismiss").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"허위 아님\"}"))
				.andExpect(status().isNoContent());

		// 마감 → 새 글 게시 가능, 임시저장 글은 삭제
		mvc.perform(post("/api/admin/managed-recruits/" + first + "/close").cookie(admin))
				.andExpect(status().isNoContent());
		mvc.perform(post("/api/admin/managed-recruits/" + first + "/close").cookie(admin))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECRUIT_NOT_OPEN"));
		String second = JsonPath.read(createRecruit(admin, clanId, "Nova second post", "OPEN", "디코 DM 허락 10/22")
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		String draft = JsonPath.read(createRecruit(admin, clanId, "Nova draft", "DRAFT", "디코 DM 허락 10/22")
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		mvc.perform(delete("/api/admin/managed-recruits/" + draft).cookie(admin)).andExpect(status().isNoContent());
		mvc.perform(get("/api/admin/managed-recruits/" + draft).cookie(admin)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE link = 'managed' AND actor_name = '운영자 민지'",
				Integer.class)).isEqualTo(8);

		// 넘겨주기: 없는 태그 404 · 심사 중 409
		handover(admin, clanId, "ZZZZ").andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("CLAN_NOT_FOUND"));
		handover(admin, clanId, "NOVA").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CLAN_NOT_APPROVED"));

		// 승인된 진짜 클랜에 이미 게시 중 글이 있으면 옮기는 게시 중 글은 마감으로
		jdbc.update("UPDATE clans SET status = 'APPROVED', verified_at = now() WHERE id = ?::uuid", realId);
		jdbc.update("UPDATE clan_teams SET status = 'ACTIVE' WHERE clan_id = ?::uuid", realId);
		String own = JsonPath.read(mvc.perform(post("/api/clans/" + realId + "/recruits").cookie(leader)
				.contentType(MediaType.APPLICATION_JSON).content(form("Real Nova own post", "OPEN")))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.recruitId");
		handover(admin, clanId, "nova").andExpect(status().isOk())
				.andExpect(jsonPath("$.clanId").value(realId))
				.andExpect(jsonPath("$.moved").value(2))
				.andExpect(jsonPath("$.closed").value(1));

		// 대신 만든 클랜은 없어지고, 모집 글은 그 클랜 것 (배지 · 링크 없음, 클랜장이 관리)
		mvc.perform(get("/api/clans/" + clanId)).andExpect(status().isNotFound());
		mvc.perform(get("/api/recruits/" + own).cookie(player)).andExpect(status().isOk());
		mvc.perform(get("/api/recruits/" + second).cookie(leader))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.clanId").value(realId))
				.andExpect(jsonPath("$.owner").value(true))
				.andExpect(jsonPath("$.managed").doesNotExist())
				.andExpect(jsonPath("$.externalJoinUrl").doesNotExist());
		mvc.perform(get("/api/clans/" + realId + "/recruits").param("status", "ALL").cookie(leader))
				.andExpect(jsonPath("$.length()").value(3))
				.andExpect(jsonPath("$[?(@.status == 'OPEN')].recruitId", Matchers.contains(own)));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM clan_recruits r JOIN users u ON u.id = r.author_user_id"
				+ " WHERE r.clan_id = ?::uuid AND u.email = 'managed-clan-leader@lftall.gg'", Integer.class, realId))
				.isEqualTo(4);
		mvc.perform(get("/api/admin/managed-recruits/" + second).cookie(admin)).andExpect(status().isNotFound());
	}

	private ResultActions createClan(Cookie admin, String joinUrl) throws Exception {
		return mvc.perform(post("/api/admin/managed-clans").cookie(admin).contentType(MediaType.APPLICATION_JSON)
				.content(clanForm(joinUrl, "[{\"game\":\"OW2\",\"server\":\"KR\"}]")));
	}

	private static String clanForm(String joinUrl, String divisions) {
		return """
				{"name":"Nova Managed","tag":"NOVA","intro":"Weekly scrims","divisions":%s,"externalJoinUrl":"%s"}"""
				.formatted(divisions, joinUrl);
	}

	private ResultActions createRecruit(Cookie admin, String clanId, String title, String status, String note)
			throws Exception {
		return mvc.perform(post("/api/admin/managed-clans/" + clanId + "/recruits").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(body(title, status, note)));
	}

	private static String body(String title, String status, String note) {
		return """
				{"recruit":%s,"sourceUrl":"https://discord.com/channels/1/2/3","permissionNote":"%s"}"""
				.formatted(form(title, status), note);
	}

	/** 모집 글 폼 — 상시 모집 (closesAt = null) */
	private static String form(String title, String status) {
		return """
				{"title":"%s","extraGames":[],"activities":["내전"],"conditions":["voice"],
				 "body":"Weekly scrims on Tue and Thu.","close":"ALWAYS","closesAt":null,"status":"%s"}"""
				.formatted(title, status);
	}

	private ResultActions handover(Cookie admin, String clanId, String tag) throws Exception {
		return mvc.perform(post("/api/admin/managed-clans/" + clanId + "/handover").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"clanTag\":\"" + tag + "\",\"memo\":\"디코 요청\"}"));
	}

	/** 디스코드 연결 (SQL 로) */
	private void linkDiscord(String email) {
		jdbc.update("""
				INSERT INTO user_identities (user_id, provider, provider_user_id, handle)
				SELECT id, 'DISCORD', 'dc-' || id, split_part(email, '@', 1) FROM users WHERE email = ?""", email);
	}

	/** 2단계 인증을 등록한 관리자(OPERATOR)를 넣고 로그인 → 관리자 세션 쿠키 */
	private Cookie admin(String email, String name) throws Exception {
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

	private Cookie signupPlayer(String email, String nickname) throws Exception {
		return mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
				{"email":"%s","password":"Passw0rd!23","role":"PLAYER","nickname":"%s","agreedToTerms":true}
				""".formatted(email, nickname)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getCookie("lftall_session");
	}

}
