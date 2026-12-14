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
import java.time.LocalDate;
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

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

// 2단계-4 통합 테스트: 구단이 올린 공고가 목록 · 상세에 나옴 → 연락처는 로그인해야 · 남의 공고 · 선수의 등록은 거절
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PostingFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 공고_등록_목록_상세_마감() throws Exception {
		Cookie org = signupOrg("posting-org@lftall.gg", "Overclock Seoul");
		Cookie player = signupPlayer("posting-player@lftall.gg", "Tanker1");
		String image = upload(org, "POSTING_IMAGE");
		String deadline = LocalDate.now().plusDays(10).toString();

		// 등록 → 201 { postingId }. 화면 폼 값 그대로 (status · id 같은 키는 무시)
		String id = JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 영입", deadline, false, image)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");

		// 목록: 화면 쿼리스트링 그대로 (지역은 표시값) → Page<JobPosting>
		mvc.perform(get("/api/postings?kind=PLAYER&level=PRO&game=OW2&position=탱커&region=한국&type=정규,계약&page=0&size=20"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.page").value(0))
				.andExpect(jsonPath("$.content[0].postingId").value(id))
				.andExpect(jsonPath("$.content[0].org.name").value("Overclock Seoul"))
				.andExpect(jsonPath("$.content[0].gameTitle").value("오버워치 2"))
				.andExpect(jsonPath("$.content[0].region").value("한국"))
				.andExpect(jsonPath("$.content[0].requiredTier").value("그랜드마스터"))
				.andExpect(jsonPath("$.content[0].description").value("1군 로스터 메인탱커를 영입합니다."))
				.andExpect(jsonPath("$.content[0].deadline").value(deadline))
				.andExpect(jsonPath("$.content[0].status").value("OPEN"))
				.andExpect(jsonPath("$.content[0].views").doesNotExist());
		mvc.perform(get("/api/postings?kind=STAFF")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/postings?q=overclock")).andExpect(jsonPath("$.totalElements").value(1));

		// 상세: 비로그인이면 연락처 없음 · 로그인하면 보임 · 섹션은 폼 블록 그대로(빈 블록은 빠짐)
		mvc.perform(get("/api/postings/" + id))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.org.name").value("Overclock Seoul"))
				.andExpect(jsonPath("$.org.gameTitles[0]").value("오버워치 2"))
				.andExpect(jsonPath("$.org.discord").doesNotExist())
				.andExpect(jsonPath("$.org.email").doesNotExist())
				.andExpect(jsonPath("$.sections.length()").value(3))
				.andExpect(jsonPath("$.sections[1].items[0]").value("OWCS 본선 경험"))
				.andExpect(jsonPath("$.sections[2].imageUrl").value(image))
				.andExpect(jsonPath("$.views").value(1));
		mvc.perform(get("/api/postings/" + id).cookie(player))
				.andExpect(jsonPath("$.org.discord").value("overclock#0001"))
				.andExpect(jsonPath("$.org.email").value("scout@overclock.gg"))
				.andExpect(jsonPath("$.views").value(2));

		// 수정 (같은 이미지는 그대로 통과) → 마감 → 목록에서 빠지고 status=all 이면 나옴 → 다시 모집
		mvc.perform(patch("/api/postings/" + id).cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("메인탱커 영입 (연장)", null, true, image)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.postingId").value(id));
		mvc.perform(patch("/api/postings/" + id + "/close").cookie(org)).andExpect(status().isNoContent());
		mvc.perform(get("/api/postings")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/postings?status=all"))
				.andExpect(jsonPath("$.content[0].status").value("CLOSED"))
				.andExpect(jsonPath("$.content[0].title").value("메인탱커 영입 (연장)"))
				.andExpect(jsonPath("$.content[0].deadline").doesNotExist());
		mvc.perform(patch("/api/postings/" + id + "/reopen").cookie(org)).andExpect(status().isNoContent());

		// 내 공고: 조회수 포함
		mvc.perform(get("/api/orgs/me/postings").cookie(org))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].postingId").value(id))
				.andExpect(jsonPath("$[0].status").value("OPEN"))
				.andExpect(jsonPath("$[0].views").value(2));

		// 구단 공개 프로필의 공고: 누구나 · 조회수 없음 · 숨긴 공고는 본인만 · 숨긴 구단은 본인 말고 404
		String orgId = JsonPath.read(mvc.perform(get("/api/orgs/me/postings").cookie(org))
				.andReturn().getResponse().getContentAsString(), "$[0].org.orgId");
		mvc.perform(get("/api/orgs/" + orgId + "/postings"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].postingId").value(id))
				.andExpect(jsonPath("$[0].views").doesNotExist());
		jdbc.update("UPDATE postings SET hidden_at = now() WHERE id = ?::uuid", id);
		mvc.perform(get("/api/orgs/" + orgId + "/postings").cookie(player)).andExpect(jsonPath("$.length()").value(0));
		mvc.perform(get("/api/orgs/" + orgId + "/postings").cookie(org)).andExpect(jsonPath("$.length()").value(1));
		jdbc.update("UPDATE orgs SET hidden_at = now() WHERE id = ?::uuid", orgId);
		mvc.perform(get("/api/orgs/" + orgId + "/postings").cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/orgs/" + orgId + "/postings").cookie(org)).andExpect(status().isOk());
		jdbc.update("UPDATE orgs SET hidden_at = NULL WHERE id = ?::uuid", orgId);
		jdbc.update("UPDATE postings SET hidden_at = NULL WHERE id = ?::uuid", id);
		mvc.perform(get("/api/orgs/" + UUID.randomUUID() + "/postings")).andExpect(status().isNotFound());

		// 맞는 공고: 게임 · 포지션 · 지역 · 레벨이 같은 선수
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON).content("""
				{"gameTitle":"오버워치 2","position":"탱커","currentTier":"마스터","level":"PRO","region":"KR"}"""))
				.andExpect(status().isOk());
		mvc.perform(get("/api/players/me/matches").cookie(player))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].postingId").value(id));
		mvc.perform(patch("/api/players/me").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content("{\"region\":\"NA\"}"));
		mvc.perform(get("/api/players/me/matches").cookie(player)).andExpect(jsonPath("$.length()").value(0));

		// 마감일이 지난 공고는 읽을 때 CLOSED · 다시 모집은 마감일부터 바꿔야 함
		jdbc.update("""
				UPDATE postings SET deadline = current_date - 2, deadline_tz = 'Asia/Seoul', closes_at = now() - interval '1 day'
				WHERE id = ?::uuid""", id);
		mvc.perform(get("/api/postings/" + id)).andExpect(jsonPath("$.status").value("CLOSED"));
		mvc.perform(patch("/api/postings/" + id + "/reopen").cookie(org))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DEADLINE_PASSED"));

		// 삭제 → 지원 내역도 같이
		String playerUser = jdbc.queryForObject("SELECT id::text FROM users WHERE email = 'posting-player@lftall.gg'",
				String.class);
		jdbc.update("INSERT INTO applications (posting_id, player_user_id, snapshot) VALUES (?::uuid, ?::uuid, '{}')",
				id, playerUser);
		mvc.perform(delete("/api/postings/" + id).cookie(org)).andExpect(status().isNoContent());
		mvc.perform(get("/api/postings/" + id)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE posting_id = ?::uuid", Integer.class, id))
				.isZero();
	}

	@Test
	void 선수의_등록_남의_공고_수정_잘못된_값은_거절() throws Exception {
		Cookie org = signupOrg("posting-org-a@lftall.gg", "Alpha Esports");
		Cookie other = signupOrg("posting-org-b@lftall.gg", "Bravo Gaming");
		Cookie player = signupPlayer("posting-player-b@lftall.gg", "Healer1");
		String deadline = LocalDate.now().plusDays(10).toString();

		// 선수 계정 → 403 NOT_ORG · 비로그인 → 401
		mvc.perform(post("/api/postings").cookie(player).contentType(MediaType.APPLICATION_JSON)
				.content(form("힐러 영입", deadline, false, null)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_ORG"));
		mvc.perform(post("/api/postings").contentType(MediaType.APPLICATION_JSON)
				.content(form("힐러 영입", deadline, false, null)))
				.andExpect(status().isUnauthorized());

		String id = JsonPath.read(mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("힐러 영입", deadline, false, null)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.postingId");

		// 남의 공고 수정 · 마감 · 삭제 → 403 NOT_POSTING_OWNER
		mvc.perform(patch("/api/postings/" + id).cookie(other).contentType(MediaType.APPLICATION_JSON)
				.content(form("가로채기", deadline, false, null)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_POSTING_OWNER"));
		mvc.perform(patch("/api/postings/" + id + "/close").cookie(other)).andExpect(status().isForbidden());
		mvc.perform(delete("/api/postings/" + id).cookie(other)).andExpect(status().isForbidden());

		// 남이 올린 이미지 → 400 INVALID_UPLOAD
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("힐러 영입", deadline, false, upload(other, "POSTING_IMAGE"))))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));

		// 연락처 없음 · 게임 미선택 · 지난 마감일 → 400
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"t","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"힐러","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"","email":"","blocks":[]}"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"t","level":"PRO","game":"all","kind":"PLAYER","position":"힐러","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"a#1","blocks":[]}"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON)
				.content(form("힐러 영입", LocalDate.now().minusDays(1).toString(), false, null)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("DEADLINE_PASSED"));

		// 신고로 숨긴 공고 → 목록에서 빠지고 남에겐 404, 올린 구단은 보임 · 없는 id → 404
		jdbc.update("UPDATE postings SET hidden_at = now() WHERE id = ?::uuid", id);
		mvc.perform(get("/api/postings")).andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(get("/api/postings/" + id).cookie(player)).andExpect(status().isNotFound());
		mvc.perform(get("/api/postings/" + id).cookie(org)).andExpect(status().isOk());
		mvc.perform(get("/api/postings/" + UUID.randomUUID())).andExpect(status().isNotFound());

		// 내 공고는 ORG 만 · 비로그인 401
		mvc.perform(get("/api/orgs/me/postings").cookie(player))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_ORG"));
		mvc.perform(get("/api/orgs/me/postings")).andExpect(status().isUnauthorized());
	}

	// ─────────── 도우미 ───────────

	/** PostingForm.tsx 가 보내는 모양 그대로 (빈 블록 하나 포함) */
	private static String form(String title, String deadline, boolean always, String imageUrl) {
		String image = imageUrl == null ? ""
				: ",{\"id\":4,\"kind\":\"image\",\"heading\":\"연습실\",\"body\":\"\",\"items\":[\"\"],\"imageUrl\":\"%s\",\"caption\":\"숙소\"}"
						.formatted(imageUrl);
		return """
				{"title":"%s","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"그랜드마스터",
				 "career":"무관","employmentType":"정규","region":"한국","deadline":"%s","always":%s,
				 "discord":"overclock#0001","email":"scout@overclock.gg","status":"OPEN",
				 "blocks":[{"id":1,"kind":"text","heading":"소개","body":"1군 로스터 메인탱커를 영입합니다.","items":[""]},
				           {"id":2,"kind":"list","heading":"이런 선수를 찾습니다","body":"","items":["OWCS 본선 경험",""]},
				           {"id":3,"kind":"text","heading":"","body":"","items":[""]}%s]}
				""".formatted(title, deadline == null ? "" : deadline, always, image);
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

}
