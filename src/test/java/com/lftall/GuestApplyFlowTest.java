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

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.lftall.application.ApplyAnswerPurgeJob;

import jakarta.servlet.http.Cookie;

// #231 비회원 지원: 로그인 없이 구단 질문만 답해서 지원 → 구단 목록에 guest → 결과 알림 없음 · IP 횟수 제한 · 마감 90일 뒤 삭제
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class GuestApplyFlowTest {

	private static final String QUESTIONS = """
			[{"id":"nick","type":"SHORT","title":"닉네임 · 디스코드","required":true},
			 {"id":"shot","type":"FILE","title":"티어 캡처","maxFiles":1}]""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	ApplyAnswerPurgeJob purgeJob;

	@AfterEach
	void 공고_정리() {
		jdbc.update("DELETE FROM postings WHERE org_id IN (SELECT id FROM orgs WHERE name LIKE 'Guest%')");
	}

	@Test
	void 비회원_지원_구단_목록과_파일() throws Exception {
		Cookie org = signupOrg("guest-org-a@lftall.gg", "Guest Alpha");
		String postingId = createPosting(org, QUESTIONS);
		String ip = "10.231.0.1";
		String file = uploadGuestFile(ip);
		assertThat(file).startsWith("http://localhost:8080/api/applications/files/");

		// 동의 없음 → 400 CONSENT_REQUIRED · 필수 답 빠짐 → 400 ANSWER_REQUIRED
		mvc.perform(guestApply(postingId, ip, answers("Tank#1", file), false))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"));
		mvc.perform(guestApply(postingId, ip, "[]", true))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("ANSWER_REQUIRED"));

		// 로그인 없이 지원 → 201
		String applicationId = JsonPath.read(mvc.perform(guestApply(postingId, ip, answers("Tank#1", file), true))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.appliedAt").exists())
				.andReturn().getResponse().getContentAsString(), "$.applicationId");

		// 이미 쓴 파일 · 회원 파일 → 400 INVALID_UPLOAD
		mvc.perform(guestApply(postingId, ip, answers("Tank#2", file), true))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_UPLOAD"));

		// 구단 목록: guest true · 프로필 · 연락처 · notices 없음 · 답 있음
		mvc.perform(get("/api/org/postings/" + postingId + "/applications").cookie(org))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].applicationId").value(applicationId))
				.andExpect(jsonPath("$[0].guest").value(true))
				.andExpect(jsonPath("$[0].nickname").doesNotExist())
				.andExpect(jsonPath("$[0].email").doesNotExist())
				.andExpect(jsonPath("$[0].playerId").doesNotExist())
				.andExpect(jsonPath("$[0].message").doesNotExist())
				.andExpect(jsonPath("$[0].notices").doesNotExist())
				.andExpect(jsonPath("$[0].status").value("REVIEW"))
				.andExpect(jsonPath("$[0].appliedPosition").value("탱커"))
				.andExpect(jsonPath("$[0].answers[0].value").value("Tank#1"))
				.andExpect(jsonPath("$[0].answers[1].values[0]").value(file));

		// 구단은 파일을 열 수 있음 (302)
		mvc.perform(get(file.substring("http://localhost:8080".length())).cookie(org))
				.andExpect(status().isFound());

		// 구단에 새 지원자 알림 — "비회원 지원"
		assertThat(jdbc.queryForObject("""
				SELECT body FROM notifications n JOIN users u ON u.id = n.user_id
				 WHERE u.email = 'guest-org-a@lftall.gg' AND n.kind = 'POSTING'""", String.class))
				.startsWith("비회원 지원");

		// 합격으로 바꿔도 결과 알림 없음
		mvc.perform(patch("/api/org/postings/" + postingId + "/applications/" + applicationId).cookie(org)
				.contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PASS\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.notified").isEmpty());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM application_notices WHERE application_id = ?::uuid",
				Integer.class, applicationId)).isZero();

		// IP 는 해시로만
		assertThat(jdbc.queryForObject("SELECT guest_ip_hash IS NOT NULL FROM applications WHERE id = ?::uuid",
				Boolean.class, applicationId)).isTrue();
	}

	@Test
	void 질문_없는_공고_용도_다른_업로드() throws Exception {
		Cookie org = signupOrg("guest-org-b@lftall.gg", "Guest Bravo");
		String noQuestions = createPosting(org, "[]");
		String ip = "10.231.0.2";

		mvc.perform(guestApply(noQuestions, ip, "[]", true))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("GUEST_APPLY_UNAVAILABLE"));
		// 없는 공고 → 404
		mvc.perform(guestApply("01900000-0000-7000-8000-000000000000", ip, "[]", true))
				.andExpect(status().isNotFound());
		// 마감 → 400 POSTING_CLOSED
		String closed = createPosting(org, QUESTIONS);
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() WHERE id = ?::uuid", closed);
		mvc.perform(guestApply(closed, ip, answers("x", null), true))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("POSTING_CLOSED"));

		// 비회원 업로드는 지원서 파일만
		mvc.perform(multipart("/api/uploads/guest").file(png()).param("purpose", "AVATAR")
				.with(r -> ip(r, ip)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_PURPOSE"));
	}

	@Test
	void 같은_IP_횟수_제한() throws Exception {
		Cookie org = signupOrg("guest-org-c@lftall.gg", "Guest Charlie");
		String postingId = createPosting(org, QUESTIONS);
		String ip = "10.231.0.3";
		for (int i = 0; i < 3; i++) {
			mvc.perform(guestApply(postingId, ip, answers("p" + i, null), true)).andExpect(status().isCreated());
		}
		mvc.perform(guestApply(postingId, ip, answers("p4", null), true))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
		// 다른 IP 는 됨
		mvc.perform(guestApply(postingId, "10.231.0.4", answers("p5", null), true)).andExpect(status().isCreated());
	}

	@Test
	void 마감_90일_뒤_줄째_삭제() throws Exception {
		Cookie org = signupOrg("guest-org-d@lftall.gg", "Guest Delta");
		String postingId = createPosting(org, QUESTIONS);
		String applicationId = JsonPath.read(mvc.perform(guestApply(postingId, "10.231.0.5", answers("old", null), true))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString(), "$.applicationId");

		// 이틀 지나면 IP 해시 비움
		jdbc.update("UPDATE applications SET applied_at = now() - interval '3 days' WHERE id = ?::uuid", applicationId);
		purgeJob.purgeAnswers();
		assertThat(jdbc.queryForObject("SELECT guest_ip_hash IS NULL FROM applications WHERE id = ?::uuid",
				Boolean.class, applicationId)).isTrue();

		// 마감 91일 → 줄째 삭제
		jdbc.update("UPDATE postings SET status = 'CLOSED', closed_at = now() - interval '91 days' WHERE id = ?::uuid",
				postingId);
		assertThat(purgeJob.purgeAnswers()).isPositive();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM applications WHERE id = ?::uuid", Integer.class,
				applicationId)).isZero();
	}

	// ─────────── 도우미 ───────────

	private static org.springframework.mock.web.MockHttpServletRequest ip(
			org.springframework.mock.web.MockHttpServletRequest r, String ip) {
		r.setRemoteAddr(ip);
		return r;
	}

	private static MockHttpServletRequestBuilder guestApply(String postingId, String ip, String answers, boolean consent) {
		return post("/api/postings/" + postingId + "/applications/guest").with(r -> ip(r, ip))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"answers\":" + answers + ",\"consent\":" + consent + "}");
	}

	/** 닉네임(nick) · 티어 캡처(shot, file 이 null 이면 빼고) */
	private static String answers(String nick, String file) {
		return file == null ? "[{\"questionId\":\"nick\",\"value\":\"%s\"}]".formatted(nick)
				: "[{\"questionId\":\"nick\",\"value\":\"%s\"},{\"questionId\":\"shot\",\"values\":[\"%s\"]}]"
						.formatted(nick, file);
	}

	private static MockMultipartFile png() throws Exception {
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
		return new MockMultipartFile("file", "tier.png", "image/png", out.toByteArray());
	}

	private String uploadGuestFile(String ip) throws Exception {
		String body = mvc.perform(multipart("/api/uploads/guest").file(png()).param("purpose", "APPLY_FILE")
				.with(r -> ip(r, ip)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.url");
	}

	private String createPosting(Cookie org, String questions) throws Exception {
		String body = mvc.perform(post("/api/postings").cookie(org).contentType(MediaType.APPLICATION_JSON).content("""
				{"title":"영입","level":"PRO","game":"오버워치 2","kind":"PLAYER","position":"탱커","tier":"all",
				 "employmentType":"정규","region":"한국","always":true,"discord":"guest#0001","blocks":[],"questions":%s}"""
				.formatted(questions)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.postingId");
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

}
