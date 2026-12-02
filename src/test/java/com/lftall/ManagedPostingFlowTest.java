package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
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
import com.lftall.discord.DiscordClient;
import com.lftall.discord.FakeDiscordClient;
import com.lftall.posting.PostingAnnounceJob;

import jakarta.servlet.http.Cookie;

// #110 통합 테스트: 미가입 팀 공고 대신 올리기 — 비관리자 404 · 구단 만들기(연락처 없이) · 공고 (허락 메모 · 지원 링크 필수) →
// 목록 · 상세 배지 · 링크 (허락 메모는 안 나감) · 사이트 안 지원 409 · #새-공고 "운영자 등록" · 신고는 숨김만 · 처리 기록 →
// 넘겨주기 (구단 계정 · 등록 확인) → 그 구단 공고가 되고 사이트 안 지원 가능
// 관리자를 만들어서 다른 테스트("관리자 없음")와 섞이지 않게 따로 DB 를 씀
@SpringBootTest(properties = { "lftall.test.db=managed",
		"lftall.discord.new-posting-channel-id=1560000000000000110" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ManagedPostingFlowTest {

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

	@Autowired
	PostingAnnounceJob announce;

	@Test
	void 대신_올리고_넘겨주기() throws Exception {
		Cookie admin = admin("managed-admin@lftall.gg", "민지");
		Cookie player = signupPlayer("managed-player@lftall.gg", "ManagedTank");
		fillProfile(player);

		// 비관리자는 주소도 없음 (404)
		mvc.perform(get("/api/admin/managed-orgs").cookie(player)).andExpect(status().isNotFound());

		// 구단 만들기 — 연락처는 안 받음 (보내도 버림)
		String orgId = JsonPath.read(mvc.perform(post("/api/admin/managed-orgs").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"Daegu Dragons","game":"OW2","league":"AMATEUR","region":"KR","intro":"대구 아마추어 팀",
						 "discord":"dragons#0001","links":[{"kind":"X","url":"https://x.com/daegudragons"}]}"""))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		mvc.perform(get("/api/orgs/" + orgId).cookie(player))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.managed").value(true))
				.andExpect(jsonPath("$.verified").value(false))
				.andExpect(jsonPath("$.discord").doesNotExist())
				.andExpect(jsonPath("$.links[0].url").value("https://x.com/daegudragons"));
		mvc.perform(get("/api/orgs").param("q", "Daegu Dragons"))
				.andExpect(jsonPath("$.content[0].managed").value(true));

		// 허락 메모 · 지원 링크가 없거나 이상하면 400
		createPosting(admin, orgId, "대신 탱커 영입", "https://forms.gle/abc", "")
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		createPosting(admin, orgId, "대신 탱커 영입", "javascript:alert(1)", "디코 DM 허락 10/22")
				.andExpect(status().isBadRequest());
		// 일반 구단에는 대신 올릴 수 없음 (404)
		Cookie org = signupOrg("managed-real@lftall.gg", "Real Dragons");
		String realOrgId = JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org))
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		createPosting(admin, realOrgId, "대신 탱커 영입", "https://forms.gle/abc", "디코 DM 허락 10/22")
				.andExpect(status().isNotFound());

		String postingId = JsonPath.read(createPosting(admin, orgId, "대신 탱커 영입", "https://forms.gle/abc",
				"디코 DM 허락 10/22").andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");

		// 상세 · 목록: 배지 + 원문 · 지원 링크, 허락 메모는 안 나감
		mvc.perform(get("/api/postings/" + postingId).cookie(player))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.org.managed").value(true))
				.andExpect(jsonPath("$.externalApplyUrl").value("https://forms.gle/abc"))
				.andExpect(jsonPath("$.sourceUrl").value("https://x.com/daegudragons/status/1"))
				.andExpect(jsonPath("$.permissionNote").doesNotExist())
				.andExpect(jsonPath("$.org.discord").doesNotExist());
		mvc.perform(get("/api/postings").param("q", "대신 탱커"))
				.andExpect(jsonPath("$.content[0].org.managed").value(true));

		// 사이트 안 지원은 막힘
		apply(player, postingId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("EXTERNAL_APPLY_ONLY"));

		// 관리자: 수정 화면 · 수정 · 목록
		mvc.perform(get("/api/admin/managed-postings/" + postingId).cookie(admin))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.permissionNote").value("디코 DM 허락 10/22"))
				.andExpect(jsonPath("$.posting.title").value("대신 탱커 영입"));
		mvc.perform(patch("/api/admin/managed-postings/" + postingId).cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(body("대신 탱커 영입 (수정)", "mailto:team@dragons.gg",
						"디코 DM 허락 10/22 · 마감일 변경")))
				.andExpect(status().isOk());
		mvc.perform(get("/api/admin/managed-orgs").cookie(admin))
				.andExpect(jsonPath("$[?(@.org.orgId == '" + orgId + "')].postings[0].title")
						.value(Matchers.contains("대신 탱커 영입 (수정)")))
				.andExpect(jsonPath("$[?(@.org.orgId == '" + orgId + "')].postings[0].externalApplyUrl")
						.value(Matchers.contains("mailto:team@dragons.gg")));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action IN ('대신 만들기', '대신 올리기',"
				+ " '대신 올린 공고 수정') AND actor_name = '운영자 민지'", Integer.class)).isEqualTo(3);

		// #새-공고: "운영자 등록" 한 줄
		announce.announce();
		assertThat(((FakeDiscordClient) discord).channelPosts()).filteredOn(p -> p.dm().url() != null && p.dm().url().endsWith(postingId))
				.singleElement().satisfies(p -> assertThat(p.dm().body()).contains("Daegu Dragons", "운영자 등록"));

		// 신고: 경고 · 정지는 제재할 회원이 없어서 409
		mvc.perform(post("/api/reports").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"kind":"공고","targetId":"%s","reason":"허위 정보","text":""}""".formatted(postingId)))
				.andExpect(status().isNoContent());
		UUID caseId = jdbc.queryForObject("SELECT id FROM report_cases WHERE target_id = ?::uuid AND status = 'OPEN'",
				UUID.class, postingId);
		mvc.perform(get("/api/admin/reports").param("status", "OPEN").cookie(admin))
				.andExpect(status().isOk());
		mvc.perform(post("/api/admin/reports/" + caseId + "/resolve").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"WARN\",\"ownerMessage\":\"경고\"}"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_MEMBER_TO_SANCTION"));
		mvc.perform(post("/api/admin/reports/" + caseId + "/dismiss").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"memo\":\"허위 아님\"}"))
				.andExpect(status().isNoContent());

		// 넘겨주기: 선수 계정 409 · 구단 정보 미등록 409 · 없는 회원 404
		handover(admin, orgId, "managed-player@lftall.gg").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("NOT_ORG_ACCOUNT"));
		handover(admin, orgId, "managed-real@lftall.gg").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ORG_NOT_REGISTERED"));
		handover(admin, orgId, "nobody@lftall.gg").andExpect(status().isNotFound());

		mvc.perform(post("/api/orgs").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"Real Dragons","game":"OW2","league":"AMATEUR","region":"KR","email":"real@dragons.gg",
				 "verify":"LATER"}"""))
				.andExpect(status().isOk());
		handover(admin, orgId, "managed-real@lftall.gg").andExpect(status().isOk())
				.andExpect(jsonPath("$.orgId").value(realOrgId))
				.andExpect(jsonPath("$.moved").value(1));

		// 대신 만든 구단은 없어지고, 공고는 그 구단 것 (배지 · 지원 링크 없음, 연락처는 구단 연락처)
		mvc.perform(get("/api/orgs/" + orgId)).andExpect(status().isNotFound());
		mvc.perform(get("/api/postings/" + postingId).cookie(player))
				.andExpect(jsonPath("$.org.orgId").value(realOrgId))
				.andExpect(jsonPath("$.org.managed").doesNotExist())
				.andExpect(jsonPath("$.externalApplyUrl").doesNotExist())
				.andExpect(jsonPath("$.org.email").value("real@dragons.gg"));
		mvc.perform(patch("/api/postings/" + postingId).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("넘겨받은 탱커 영입", "real@dragons.gg")))
				.andExpect(status().isOk());
		apply(player, postingId).andExpect(status().isCreated());
		mvc.perform(get("/api/admin/managed-postings/" + postingId).cookie(admin)).andExpect(status().isNotFound());
	}

	// 마감일이 지나 자동 마감된 공고: 마감일을 미루거나 상시로 고치면 다시 모집 중. 직접 마감한 공고는 그대로 (#140)
	@Test
	void 마감일_미루면_다시_모집() throws Exception {
		Cookie admin = admin("reopen-admin@lftall.gg", "수아");
		String orgId = JsonPath.read(mvc.perform(post("/api/admin/managed-orgs").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"name":"Busan Waves","game":"OW2","league":"AMATEUR","region":"KR","intro":"부산 팀"}"""))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.orgId");
		String later = id(createPosting(admin, orgId, "미룰 공고", "https://forms.gle/a", "허락 12/02"));
		String always = id(createPosting(admin, orgId, "상시로 바꿀 공고", "https://forms.gle/b", "허락 12/02"));
		String manual = id(createPosting(admin, orgId, "직접 마감 공고", "https://forms.gle/c", "허락 12/02"));

		// 셋 다 마감일이 어제로 지남 → 자동 마감 작업. manual 은 그 전에 직접 마감
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() - interval '3 days' WHERE id = ?::uuid",
				manual);
		jdbc.update("""
				UPDATE postings SET deadline = current_date - 1, closes_at = date_trunc('day', now())
				WHERE id IN (?::uuid, ?::uuid, ?::uuid)""", later, always, manual);
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = closes_at WHERE status = 'OPEN' AND closes_at <= now()");
		for (String id : new String[] { later, always, manual }) {
			mvc.perform(get("/api/postings/" + id)).andExpect(jsonPath("$.status").value("CLOSED"));
		}

		// 마감일 미룸 · 상시로 바꿈 → 다시 모집 중 (관리자 화면에서 수정)
		edit(admin, later, false).andExpect(status().isOk());
		edit(admin, always, true).andExpect(status().isOk());
		// 직접 마감한 공고는 날짜를 바꿔도 마감 그대로 (다시 모집은 따로)
		edit(admin, manual, true).andExpect(status().isOk());

		mvc.perform(get("/api/postings/" + later)).andExpect(jsonPath("$.status").value("OPEN"));
		mvc.perform(get("/api/postings/" + always)).andExpect(jsonPath("$.status").value("OPEN"))
				.andExpect(jsonPath("$.deadline").doesNotExist());
		mvc.perform(get("/api/postings/" + manual)).andExpect(jsonPath("$.status").value("CLOSED"));
	}

	private String id(ResultActions created) throws Exception {
		return JsonPath.read(created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(),
				"$.postingId");
	}

	/** 대신 올린 공고 수정: always 면 상시모집, 아니면 마감일 10일 뒤 */
	private ResultActions edit(Cookie admin, String postingId, boolean always) throws Exception {
		String f = form("고친 공고", null);
		if (always) {
			f = f.replace("\"always\":false", "\"always\":true").replaceAll("\"deadline\":\"[0-9-]+\"", "\"deadline\":\"\"");
		}
		return mvc.perform(patch("/api/admin/managed-postings/" + postingId).cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"posting":%s,"externalApplyUrl":"https://forms.gle/z","permissionNote":"허락 12/02"}"""
						.formatted(f)));
	}

	private ResultActions createPosting(Cookie admin, String orgId, String title, String applyUrl, String note)
			throws Exception {
		return mvc.perform(post("/api/admin/managed-orgs/" + orgId + "/postings").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content(body(title, applyUrl, note)));
	}

	private static String body(String title, String applyUrl, String note) {
		return """
				{"posting":%s,"externalApplyUrl":"%s","sourceUrl":"https://x.com/daegudragons/status/1",
				 "permissionNote":"%s"}""".formatted(form(title, null), applyUrl, note);
	}

	/** 공고 폼 — 대신 올린 공고는 연락처 없이 (email = null), 구단 계정이 고칠 땐 email 을 넣음 */
	private static String form(String title, String email) {
		return """
				{"title":"%s","level":"AMATEUR","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"마스터",
				 "employmentType":"트라이아웃","region":"한국","deadline":"%s","always":false%s,
				 "blocks":[{"kind":"text","heading":"소개","body":"대구 아마추어 팀입니다."}]}"""
				.formatted(title, LocalDate.now().plusDays(10), email == null ? "" : ",\"email\":\"" + email + "\"");
	}

	private ResultActions apply(Cookie player, String postingId) throws Exception {
		return mvc.perform(post("/api/postings/" + postingId + "/applications").cookie(player)
				.contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"지원합니다\"}"));
	}

	private ResultActions handover(Cookie admin, String orgId, String email) throws Exception {
		return mvc.perform(post("/api/admin/managed-orgs/" + orgId + "/handover").cookie(admin)
				.contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\",\"memo\":\"디코 요청\"}"));
	}

	private void fillProfile(Cookie player) throws Exception {
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"AMATEUR","region":"KR"}"""))
				.andExpect(status().isOk());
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
