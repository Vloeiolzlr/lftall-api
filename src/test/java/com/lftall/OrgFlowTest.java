package com.lftall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Map;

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

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

// 3단계 통합 테스트: 구단 정보 수정이 /api/orgs/me · 공개 프로필에 반영 → 인증 서류를 내면 심사 대기 →
// 대기 중 중복 · 남의 구단 · 남이 올린 파일은 거절
// 7-12: 구단 목록 (거르기 · 정렬 · 모집 중 공고 수) · /api/orgs/me 의 인증 상태 · 인증된 구단은 다시 못 냄
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrgFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 구단_등록_수정_인증_신청() throws Exception {
		Cookie org = signupOrg("org-flow@lftall.gg", "Busan Barrier");
		String logo = upload(org, "ORG_LOGO", "logo.png", png());

		// 등록(POST) = 가입 때 만든 내 구단을 채움. 지금 폼은 주 종목 하나 → 맨 앞으로, 가입 때 고른 나머지는 유지
		String orgId = JsonPath.read(mvc.perform(post("/api/orgs").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Busan Barrier", "\"game\":\"발로란트\"", "LATER", null, logo)))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.orgId");

		mvc.perform(get("/api/orgs/me").cookie(org))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.orgId").value(orgId))
				.andExpect(jsonPath("$.name").value("Busan Barrier"))
				.andExpect(jsonPath("$.region").value("한국"))
				.andExpect(jsonPath("$.gameTitles[0]").value("발로란트"))
				.andExpect(jsonPath("$.gameTitles[1]").value("오버워치 2"))
				.andExpect(jsonPath("$.verified").value(false))
				.andExpect(jsonPath("$.verification").value("NONE"))
				.andExpect(jsonPath("$.logoUrl").value(logo));

		// 공개 프로필: 비로그인은 연락처 없음 · level 은 league 로 정해짐(보낸 PRO 무시) · 빈 채널은 빠짐
		mvc.perform(get("/api/orgs/" + orgId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.gameTitle").value("발로란트"))
				.andExpect(jsonPath("$.gameTitles[0]").value("발로란트"))
				.andExpect(jsonPath("$.gameTitles[1]").value("오버워치 2"))
				.andExpect(jsonPath("$.region").value("KR"))
				.andExpect(jsonPath("$.league").value("AMATEUR"))
				.andExpect(jsonPath("$.level").value("AMATEUR"))
				.andExpect(jsonPath("$.founded").value("2023"))
				.andExpect(jsonPath("$.links.length()").value(1))
				.andExpect(jsonPath("$.links[0].url").value("https://x.com/busanbarrier"))
				.andExpect(jsonPath("$.discord").doesNotExist())
				.andExpect(jsonPath("$.email").doesNotExist());
		mvc.perform(get("/api/orgs/" + orgId).cookie(org))
				.andExpect(jsonPath("$.discord").value("busan#0001"))
				.andExpect(jsonPath("$.email").value("manager@busanbarrier.gg"));

		// 수정(PATCH) + 인증 신청 → 심사 대기. gameTitles 가 오면 덮어씀
		String doc = upload(org, "VERIFY_DOC", "biz.pdf", pdf());
		mvc.perform(patch("/api/orgs/" + orgId).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Busan Barrier GG", "\"gameTitles\":[\"OW2\"]", "BUSINESS", doc, null)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.orgId").value(orgId));
		mvc.perform(get("/api/orgs/me").cookie(org))
				.andExpect(jsonPath("$.name").value("Busan Barrier GG"))
				.andExpect(jsonPath("$.verification").value("PENDING"))
				.andExpect(jsonPath("$.gameTitles.length()").value(1))
				.andExpect(jsonPath("$.logoUrl").value(logo)); // logoUrl 을 안 보내면 그대로

		Map<String, Object> v = jdbc.queryForMap("""
				SELECT v.status, v.route, v.applicant_email, v.facts::text AS facts, v.resubmit, d.doc_type
				FROM org_verifications v JOIN org_verification_docs d ON d.verification_id = v.id
				WHERE v.org_id = ?::uuid""", orgId);
		assertThat(v.get("status")).isEqualTo("PENDING");
		assertThat(v.get("route")).isEqualTo("BUSINESS");
		assertThat(v.get("applicant_email")).isEqualTo("org-flow@lftall.gg");
		assertThat((String) v.get("facts")).contains("사업자등록번호", "220-81-12345");
		assertThat(v.get("resubmit")).isEqualTo(false);
		assertThat(v.get("doc_type")).isEqualTo("사업자등록증");

		// 대기 중 다시 신청 → 409, 같이 보낸 구단명 변경도 취소됨
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Renamed", "\"game\":\"OW2\"", "LEAGUE", doc, null)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("VERIFICATION_PENDING"));
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.name").value("Busan Barrier GG"));

		// 반려 + 재제출 허용 → 다시 낼 수 있음 (resubmit = true)
		jdbc.update("""
				UPDATE org_verifications SET status = 'REJECTED', decided_at = now(), allow_resubmit = true
				WHERE org_id = ?::uuid""", orgId);
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Busan Barrier GG", "\"game\":\"OW2\"", "LEAGUE", doc, null)))
				.andExpect(status().isOk());
		assertThat(jdbc.queryForObject("""
				SELECT resubmit FROM org_verifications WHERE org_id = ?::uuid AND status = 'PENDING'""",
				Boolean.class, orgId)).isTrue();

		// 반려 + 재제출 불가 → 409
		jdbc.update("""
				UPDATE org_verifications SET status = 'REJECTED', decided_at = now(), allow_resubmit = false
				WHERE org_id = ?::uuid AND status = 'PENDING'""", orgId);
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.verification").value("REJECTED"));
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Busan Barrier GG", "\"game\":\"OW2\"", "LEAGUE", doc, null)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RESUBMIT_NOT_ALLOWED"));

		// 인증된 구단 → VERIFIED, 다시 내면 409 (서류가 없어도 상태가 먼저) · LATER 로 정보 수정은 됨
		jdbc.update("UPDATE orgs SET verified = true, verified_at = now() WHERE id = ?::uuid", orgId);
		mvc.perform(get("/api/orgs/me").cookie(org)).andExpect(jsonPath("$.verification").value("VERIFIED"));
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Busan Barrier GG", "\"game\":\"OW2\"", "BUSINESS", null, null)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ALREADY_VERIFIED"));
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Busan Barrier GG", "\"game\":\"OW2\"", "LATER", null, null)))
				.andExpect(status().isOk());
	}

	@Test
	void 구단_목록_거르기_정렬() throws Exception {
		// 이름이 모두 Listq 로 시작 → q=listq 로 이 테스트 구단만 봄 (대소문자 무시)
		Cookie a = signupOrg("org-list-a@lftall.gg", "Listq Alpha");   // 등록 · AMATEUR · 공고 0
		Cookie b = signupOrg("org-list-b@lftall.gg", "Listq Bravo");   // 등록 · PRO · 모집 중 2 (+ 마감 · 숨김 · 기한 지남)
		Cookie c = signupOrg("org-list-c@lftall.gg", "Listq Charlie"); // 등록 · PRO · 발로란트 · 모집 중 1 · 인증됨
		signupOrg("org-list-d@lftall.gg", "Listq Delta");              // 등록 안 함 → 빠짐
		Cookie e = signupOrg("org-list-e@lftall.gg", "Listq Echo");    // 등록했지만 숨김 → 빠짐
		mvc.perform(post("/api/orgs").cookie(a).contentType(MediaType.APPLICATION_JSON)
				.content(form("Listq Alpha", "\"game\":\"OW2\"", "LATER", null, null))).andExpect(status().isOk());
		String bId = register(b, "Listq Bravo", "\"game\":\"OW2\"", "TIER2");
		String cId = register(c, "Listq Charlie", "\"gameTitles\":[\"VAL\"]", "TIER1");
		String eId = register(e, "Listq Echo", "\"game\":\"OW2\"", "TIER1");
		jdbc.update("UPDATE orgs SET hidden_at = now() WHERE id = ?::uuid", eId);
		jdbc.update("UPDATE orgs SET verified = true, verified_at = now() WHERE id = ?::uuid", cId);
		try {
			listAndFilter(bId, cId);
		}
		finally { // 공고 목록 테스트(PostingFlowTest)가 전체 건수를 세므로 넣은 공고는 지움
			jdbc.update("DELETE FROM postings WHERE title = 'list'");
		}
	}

	private void listAndFilter(String bId, String cId) throws Exception {
		posting(bId, "OPEN", null, false);
		posting(bId, "OPEN", null, false);
		posting(bId, "CLOSED", null, false);
		posting(bId, "OPEN", null, true);
		posting(bId, "OPEN", "now() - interval '1 hour'", false);
		posting(cId, "OPEN", "now() + interval '3 days'", false);

		// 비로그인 · 모집 중 많은 순 (Bravo 2 → Charlie 1 → Alpha 0) · 등록 전 · 숨긴 구단 빠짐
		mvc.perform(get("/api/orgs").param("q", "listq"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(3))
				.andExpect(jsonPath("$.page").value(0))
				.andExpect(jsonPath("$.size").value(20))
				.andExpect(jsonPath("$.content[0].orgId").value(bId))
				.andExpect(jsonPath("$.content[0].openPostings").value(2))
				.andExpect(jsonPath("$.content[0].level").value("PRO"))
				.andExpect(jsonPath("$.content[0].region").value("한국"))
				.andExpect(jsonPath("$.content[0].gameTitles[0]").value("오버워치 2"))
				.andExpect(jsonPath("$.content[0].verified").value(false))
				.andExpect(jsonPath("$.content[0].discord").doesNotExist())
				.andExpect(jsonPath("$.content[1].name").value("Listq Charlie"))
				.andExpect(jsonPath("$.content[1].verified").value(true))
				.andExpect(jsonPath("$.content[2].name").value("Listq Alpha"))
				.andExpect(jsonPath("$.content[2].level").value("AMATEUR"))
				.andExpect(jsonPath("$.content[2].openPostings").value(0));

		// 거르기: game (코드 · 표시값 둘 다) · level · 이름 일부 · all = 안 거름 · 페이지
		mvc.perform(get("/api/orgs").param("q", "listq").param("game", "OW2"))
				.andExpect(jsonPath("$.totalElements").value(2));
		mvc.perform(get("/api/orgs").param("q", "listq").param("game", "발로란트"))
				.andExpect(jsonPath("$.content[0].orgId").value(cId))
				.andExpect(jsonPath("$.totalElements").value(1));
		mvc.perform(get("/api/orgs").param("q", "listq").param("level", "AMATEUR"))
				.andExpect(jsonPath("$.content[0].name").value("Listq Alpha"))
				.andExpect(jsonPath("$.totalElements").value(1));
		mvc.perform(get("/api/orgs").param("q", "listq").param("level", "PRO").param("game", "all"))
				.andExpect(jsonPath("$.totalElements").value(2));
		mvc.perform(get("/api/orgs").param("q", "LISTQ BRA"))
				.andExpect(jsonPath("$.content[0].orgId").value(bId))
				.andExpect(jsonPath("$.totalElements").value(1));
		mvc.perform(get("/api/orgs").param("q", "listq").param("page", "1").param("size", "2"))
				.andExpect(jsonPath("$.content.length()").value(1))
				.andExpect(jsonPath("$.content[0].name").value("Listq Alpha"))
				.andExpect(jsonPath("$.totalElements").value(3));
		mvc.perform(get("/api/orgs").param("q", "listq%")).andExpect(jsonPath("$.totalElements").value(0));

		// 잘못된 값 → 400
		mvc.perform(get("/api/orgs").param("level", "TIER1"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(get("/api/orgs").param("game", "starcraft")).andExpect(status().isBadRequest());
		mvc.perform(get("/api/orgs").param("size", "51")).andExpect(status().isBadRequest());
	}

	@Test
	void 남의_구단_남의_파일_선수_계정은_거절() throws Exception {
		Cookie org = signupOrg("org-deny-a@lftall.gg", "Alpha Org");
		Cookie other = signupOrg("org-deny-b@lftall.gg", "Bravo Org");
		Cookie player = signupPlayer("org-deny-player@lftall.gg", "OrgDenyPlayer");
		String orgId = JsonPath.read(mvc.perform(get("/api/orgs/me").cookie(org))
				.andReturn().getResponse().getContentAsString(), "$.orgId");

		// 비로그인 → 401 · 선수 → 403 NOT_ORG
		mvc.perform(get("/api/orgs/me")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/orgs/me").cookie(player))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_ORG"));
		mvc.perform(post("/api/orgs").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content(form("Player Org", "\"game\":\"OW2\"", "LATER", null, null)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_ORG"));

		// 남의 구단 수정 → 403 NOT_ORG_OWNER
		mvc.perform(patch("/api/orgs/" + orgId).cookie(other).contentType(MediaType.APPLICATION_JSON)
				.content(form("Hijack", "\"game\":\"OW2\"", "LATER", null, null)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_ORG_OWNER"));

		// 남이 올린 로고 · 남이 올린 인증 서류 → 400 INVALID_UPLOAD
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Alpha Org", "\"game\":\"OW2\"", "LATER", null,
						upload(other, "ORG_LOGO", "logo.png", png()))))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Alpha Org", "\"game\":\"OW2\"", "BUSINESS",
						upload(other, "VERIFY_DOC", "biz.pdf", pdf()), null)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));

		// 서류 없이 인증 신청 → 400 VERIFY_DOC_REQUIRED · 연락처 없음 · 지역 미선택 → 400 VALIDATION_FAILED
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("Alpha Org", "\"game\":\"OW2\"", "BUSINESS", null, null)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VERIFY_DOC_REQUIRED"));
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"Alpha Org","game":"OW2","league":"TIER1","region":"KR","discord":"","email":"","links":[],"verify":"LATER"}"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(patch("/api/orgs/me").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"name":"Alpha Org","game":"OW2","league":"TIER1","region":"all","discord":"a#1","links":[],"verify":"LATER"}"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM org_verifications WHERE org_id = ?::uuid", Integer.class,
				orgId)).isZero();

		// 신고로 숨긴 구단 → 남에겐 404, 본인은 보임 · 없는 id → 404
		jdbc.update("UPDATE orgs SET hidden_at = now() WHERE id = ?::uuid", orgId);
		mvc.perform(get("/api/orgs/" + orgId).cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/orgs/" + orgId).cookie(org)).andExpect(status().isOk());
		mvc.perform(get("/api/orgs/not-a-uuid")).andExpect(status().isNotFound());
	}

	// ─────────── 도우미 ───────────

	/** 구단 등록 (리그만 바꿔서) → orgId */
	private String register(Cookie who, String name, String games, String league) throws Exception {
		return JsonPath.read(mvc.perform(post("/api/orgs").cookie(who).contentType(MediaType.APPLICATION_JSON)
				.content(form(name, games, "LATER", null, null).replace("\"league\":\"AMATEUR\"",
						"\"league\":\"" + league + "\"")))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(), "$.orgId");
	}

	/** 공고 한 줄 바로 넣기. closesAt = SQL 식 (null = 상시모집) */
	private void posting(String orgId, String status, String closesAt, boolean hidden) {
		jdbc.update("""
				INSERT INTO postings (org_id, title, game, position, employment_type, level, region, status,
				                      deadline, deadline_tz, closes_at, hidden_at, contact_discord)
				VALUES (?::uuid, 'list', 'OW2', '탱커', '정규', 'PRO', 'KR', ?, %s, %s, %s, %s, 'list#0001')""".formatted(
				closesAt == null ? "NULL" : "(" + closesAt + ")::date", closesAt == null ? "NULL" : "'Asia/Seoul'",
				closesAt == null ? "NULL" : closesAt, hidden ? "now()" : "NULL"), orgId, status);
	}

	/** OrgOnboardingForm.tsx 가 보내는 모양 그대로 (+ logoUrl · verifyFileUrl). games = "\"game\":…" 또는 "\"gameTitles\":[…]" */
	private static String form(String name, String games, String verify, String verifyFileUrl, String logoUrl) {
		return """
				{"name":"%s","level":"PRO",%s,"league":"AMATEUR","region":"KR","founded":"2023",
				 "intro":"부산 지역 오버워치 아마추어 팀입니다.","discord":"busan#0001","email":"manager@busanbarrier.gg",
				 "links":[{"id":1,"kind":"X","url":"https://x.com/busanbarrier"},{"id":2,"kind":"YouTube","url":""}],
				 "verify":"%s","verifyRef":"220-81-12345"%s%s}
				""".formatted(name, games, verify,
				verifyFileUrl == null ? "" : ",\"verifyFileUrl\":\"" + verifyFileUrl + "\"",
				logoUrl == null ? "" : ",\"logoUrl\":\"" + logoUrl + "\"");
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

	private String upload(Cookie who, String purpose, String fileName, byte[] bytes) throws Exception {
		String body = mvc.perform(multipart("/api/uploads")
				.file(new MockMultipartFile("file", fileName, "application/octet-stream", bytes))
				.param("purpose", purpose).cookie(who))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

	private static byte[] png() throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		return out.toByteArray();
	}

	private static byte[] pdf() {
		return "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes();
	}

}
